"""OpenAI-compatible chat-completions client with structured-output validation.

Works against any provider that speaks the OpenAI chat-completions JSON shape:
OpenAI itself, Ollama (post-0.4), vLLM, llama.cpp's `--api`, OpenRouter,
Anthropic via OpenAI-compat proxies, etc.

Strategy:
1. Send the chat completion with `response_format = {"type": "json_schema", ...}`
   so the provider itself constrains the answer to the Pydantic schema. The
   schema stays out of the prompt on purpose: a small model handed a schema as
   text tends to hand the schema straight back instead of filling it in
   (issue #102).
2. If the provider turns that request down in a way that says it does not know
   the mode, fall back to `{"type": "json_object"}` with the schema inlined in
   the system prompt. If it turns that down too (Anthropic accepts only strict
   `json_schema` and refuses some schemas), send no `response_format` at all.
   The client keeps the shape that worked for the rest of its life.
   A rejection that reads like a real one (bad key, unknown model, rate limit)
   is never downgraded: it raises ProviderRejected as before.
3. Parse the assistant message as JSON, then validate against the Pydantic
   schema.
4. On ValidationError, retry once with the validation error appended to the
   user message. If the answer left out a required key or added one the schema
   forbids, the provider accepted `json_schema` mode without applying it
   (Ollama's cloud models do exactly that), so the retry and every later call
   also spell the schema out in the prompt.
5. On second failure or non-JSON output, raise ProviderParseError.
"""

from __future__ import annotations

import asyncio
import json
import logging
import re
from time import monotonic
from typing import NamedTuple, TypeVar

import httpx
from pydantic import BaseModel, ValidationError

from quinio_server.core.tls import tls_context

logger = logging.getLogger(__name__)

T = TypeVar("T", bound=BaseModel)

# Issue #102: a provider that does not know `json_schema` mode says so with a
# 4xx. These are the codes seen for "I don't understand this parameter": 400
# from OpenAI and most compat shims, 404 from older Ollama routes, 422 from
# servers that validate the body with FastAPI. 401, 403 and 429 are absent on
# purpose; those are answers about the caller, not about the request shape.
_MODE_REJECTION_STATUSES = frozenset({400, 404, 422})

# On top of the status, the body has to name the parameter or complain about an
# unknown one. "model not found" and "invalid api key" match nothing here and
# stay ProviderRejected. A false positive costs the extra requests and nothing
# else: the fallback calls re-send in plainer shapes, the genuine rejection
# comes back from those, and no shape that failed is remembered.
_MODE_REJECTION_MARKERS = (
    "response_format",
    "response format",
    "json_schema",
    "json schema",
    "unsupported parameter",
    "unsupported_parameter",
    "unknown parameter",
    "unknown_parameter",
    "unrecognized parameter",
    "unrecognized_keys",
    "invalid parameter",
    "invalid_parameter",
    "extra inputs are not permitted",
    "extra fields not permitted",
)

# A provider that applied the schema cannot produce these: every runtime that
# enforces `json_schema` keeps required keys and refuses the ones the schema
# forbids. Wrong values and cut-off answers are left out on purpose, since they
# can slip past enforcement and the retry's error message is enough for them.
_SCHEMA_IGNORED_ERRORS = frozenset({"missing", "extra_forbidden"})


def _schema_was_ignored(err: json.JSONDecodeError | ValidationError) -> bool:
    return isinstance(err, ValidationError) and any(
        e["type"] in _SCHEMA_IGNORED_ERRORS
        for e in err.errors(include_url=False, include_input=False)
    )


def _error_count(err: json.JSONDecodeError | ValidationError) -> int:
    """How many things were wrong, without saying what they were."""
    return err.error_count() if isinstance(err, ValidationError) else 1


_MAX_ERROR_KINDS = 5


def _schema_field_names(schema: type[BaseModel]) -> set[str]:
    names: set[str] = set()
    pending: list = [schema.model_json_schema()]
    while pending:
        node = pending.pop()
        if isinstance(node, dict):
            if isinstance(node.get("properties"), dict):
                names.update(node["properties"])
            pending.extend(node.values())
        elif isinstance(node, list):
            pending.extend(node)
    return names


def _error_kinds(err: json.JSONDecodeError | ValidationError, schema: type[BaseModel]) -> str:
    """What was wrong and where, never what the model wrote (issue #102).

    Each entry is an error type at a location: ``string_too_long@analysis``,
    ``missing@author``. A location keeps only the schema's own field names and
    list indexes; any other part (an extra key the model invented, a key of a
    free-form dict) reads ``*``, because it is model text. For invalid JSON the
    parser's reason is kept, ``json_invalid@root[EOF while parsing a string at
    line 1 column 812]``: it quotes nothing and is what tells a cut-off answer
    apart. The error message and the input value are never used.
    """
    if isinstance(err, json.JSONDecodeError):
        return f"json_invalid@root[{err.msg}: line {err.lineno} column {err.colno}]"
    fields = _schema_field_names(schema)
    kinds = []
    for e in err.errors(include_url=False, include_input=False):
        where = ".".join(str(p) if isinstance(p, int) or p in fields else "*" for p in e["loc"])
        kind = f"{e['type']}@{where or 'root'}"
        reason = (e.get("ctx") or {}).get("error") if e["type"] == "json_invalid" else None
        if reason:
            kind += f"[{reason}]"
        kinds.append(kind)
    if len(kinds) > _MAX_ERROR_KINDS:
        kinds[_MAX_ERROR_KINDS:] = [f"+{len(kinds) - _MAX_ERROR_KINDS} more"]
    return ",".join(kinds)


class ProviderError(Exception):
    """Base for AI provider failures."""


class ProviderUnreachable(ProviderError):
    def __init__(self, message: str, *, status_code: int | None = None) -> None:
        super().__init__(message)
        self.status_code = status_code


class ProviderTimeout(ProviderError):
    pass


class ProviderParseError(ProviderError):
    """``cut_off``: the answer ended at the provider's output limit."""

    def __init__(self, message: str, *, cut_off: bool = False) -> None:
        super().__init__(message)
        self.cut_off = cut_off


class ProviderRefused(ProviderParseError):
    """The model or the provider's filter declined to answer. Asking again in
    the same words gets the same refusal, so it is not retried."""


class ProviderRejected(ProviderError):
    """Provider rejected the request (4xx). Carries status_code for caller logic."""

    def __init__(self, status_code: int, message: str) -> None:
        self.status_code = status_code
        super().__init__(message)


class _ResponseFormatUnsupported(ProviderRejected):
    """Internal: the provider refused `json_schema` mode (issue #102).

    `chat_structured` catches it, downgrades the client and calls again. It
    subclasses ProviderRejected so that if it ever escapes that narrow window
    it still reads as the rejection it is, with the right status code.
    """


_UPSTREAM_MODEL_TTL_S = 60

_WEAKER_FORMAT = {"json_schema": "json_object", "json_object": None}

# A whole answer wrapped in one Markdown code fence.
_CODE_FENCE = re.compile(r"```\w*[ \t]*\r?\n(.*)\n```", re.DOTALL)

# The values worth a log line. Anything else is provider text.
_FINISH_REASONS = frozenset({"stop", "length", "content_filter", "tool_calls"})


def _looks_like_mode_rejection(status_code: int, body: str) -> bool:
    """Does this 4xx mean "I don't know `json_schema`" or a genuine "no"?

    Conservative on purpose: the answer has to carry one of the
    parameter-complaint status codes AND name the parameter. Everything else,
    including every credential and unknown-model failure, stays a real
    rejection.
    """
    if status_code not in _MODE_REJECTION_STATUSES:
        return False
    haystack = body.lower()
    return any(marker in haystack for marker in _MODE_REJECTION_MARKERS)


class _Shape(NamedTuple):
    """How a request asks for structured output."""

    format: str | None
    schema_in_prompt: bool


class AIClient:
    def __init__(
        self,
        *,
        base_url: str,
        api_key: str | None,
        model: str,
        temperature: float | None = 0.2,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self._base_url = base_url.rstrip("/")
        self._api_key = api_key
        self._model = model
        self._temperature = temperature
        self._transport = transport  # tests inject MockTransport; prod is None
        self._user_agent = "quinio-server"
        # Issue #102: the plainest shape this provider needed, once it answered
        # in it: json_schema -> json_object -> None (no response_format). One
        # AIClient serves the whole process (see main.create_app), so the probe
        # is paid once per deploy, not once per insight.
        self._format: str | None = "json_schema"
        # Goes True with the downgrade above, or the first time a provider shows
        # it accepted `json_schema` mode and ignored it, and stays there. Not
        # from the start: the schema text roughly triples the prompt.
        self._schema_in_prompt = False
        # The alias target last read, a failed read included, and when it expires.
        self._upstream_model: str | None = None
        self._upstream_model_until = 0.0
        self._upstream_model_lock = asyncio.Lock()

    async def resolve_upstream_model(self) -> str | None:
        """The current target of an alias, read at most once a minute.

        Clients ask for the AI configuration to draw their screens, so a slow
        router must not delay each of them. Callers that arrive together share
        one read.
        """
        async with self._upstream_model_lock:
            if monotonic() >= self._upstream_model_until:
                self._upstream_model = await self._read_upstream_model()
                self._upstream_model_until = monotonic() + _UPSTREAM_MODEL_TTL_S
            return self._upstream_model

    async def _read_upstream_model(self) -> str | None:
        """Read the current target of an alias from a compatible router catalog."""
        try:
            async with asyncio.timeout(2), self._build_client(2) as http:
                response = await http.get(f"{self._base_url}/models")
                response.raise_for_status()
                catalog = response.json()
        except (httpx.HTTPError, TimeoutError, ValueError):
            return None

        entries = catalog.get("data") if isinstance(catalog, dict) else None
        if not isinstance(entries, list):
            return None
        for entry in entries:
            if isinstance(entry, dict) and entry.get("id") == self._model:
                target = entry.get("upstream_model")
                if isinstance(target, str) and 0 < len(target) <= 200 and target.isprintable():
                    return target
        return None

    async def chat_structured(
        self,
        *,
        system: str,
        user: str,
        schema: type[T],
        timeout_s: float,
    ) -> T:
        async with self._build_client(timeout_s) as http:
            # The shape of this call. Another call can change the shared one
            # while this one waits for its answer.
            shape = _Shape(self._format, self._schema_in_prompt)
            messages = self._compose_messages(system, user, schema, shape)
            may_retry = True
            while True:
                try:
                    response_text, finish = await self._do_call(
                        http, messages, schema, shape, timeout_s=timeout_s, may_retry=may_retry
                    )
                    break
                except _ResponseFormatUnsupported:
                    may_retry = False  # Only the initial request gets an availability retry.
                    # The provider cannot enforce the schema itself, so ask for
                    # less and paste the schema in the prompt.
                    shape = _Shape(_WEAKER_FORMAT[shape.format], schema_in_prompt=True)
                    messages = self._compose_messages(system, user, schema, shape)
            if not may_retry:
                self._format, self._schema_in_prompt = shape
            try:
                return self._parse(response_text, schema)
            except (json.JSONDecodeError, ValidationError) as first_err:
                # Facts only. A ValidationError stringifies with
                # `input_value=...`, which is a slice of the provider's answer,
                # and operator logs are no place for it (issue #102). The retry
                # message below still carries the full error, on purpose: the
                # model needs to see what it got wrong.
                first_kinds = _error_kinds(first_err, schema)
                logger.info(
                    "ai.client.validation_retry error_class=%s errors=%d chars=%d "
                    "format=%s schema_in_prompt=%s finish_reason=%s kinds=%s",
                    type(first_err).__name__,
                    _error_count(first_err),
                    len(response_text),
                    shape.format,
                    shape.schema_in_prompt,
                    finish,
                    first_kinds,
                )
                ignored = not shape.schema_in_prompt and _schema_was_ignored(first_err)
                if ignored:
                    shape = shape._replace(schema_in_prompt=True)
                    logger.info(
                        "ai.client.schema_in_prompt model=%s reason=provider_ignored_json_schema",
                        self._model,
                    )
                    messages = self._compose_messages(system, user, schema, shape)
                retry_messages = list(messages)
                retry_messages.append({"role": "assistant", "content": response_text})
                retry_messages.append(
                    {
                        "role": "user",
                        "content": (
                            "The previous response failed validation against the schema. "
                            f"Validation error: {first_err}. Reply again with a valid JSON "
                            "object that conforms exactly to the schema. Output only JSON."
                        ),
                    }
                )
                retry_text, finish = await self._do_call(
                    http, retry_messages, schema, shape, timeout_s=timeout_s
                )
                if ignored:
                    self._schema_in_prompt = True
                try:
                    return self._parse(retry_text, schema)
                except (json.JSONDecodeError, ValidationError) as second_err:
                    second_kinds = _error_kinds(second_err, schema)
                    logger.info(
                        "ai.client.validation_failed error_class=%s errors=%d chars=%d "
                        "format=%s schema_in_prompt=%s finish_reason=%s kinds=%s",
                        type(second_err).__name__,
                        _error_count(second_err),
                        len(retry_text),
                        shape.format,
                        shape.schema_in_prompt,
                        finish,
                        second_kinds,
                    )
                    # `from None`: a chained ValidationError would print its
                    # input_value in any traceback of this error.
                    cut_off = finish == "length"
                    raise ProviderParseError(
                        f"Validation failed twice; first: {first_kinds} "
                        f"({len(response_text)} chars); second: {second_kinds} "
                        f"({len(retry_text)} chars)"
                        + ("; answer cut off at the output limit" if cut_off else ""),
                        cut_off=cut_off,
                    ) from None

    @staticmethod
    def _compose_messages(system: str, user: str, schema: type[T], shape: _Shape) -> list[dict]:
        if not shape.schema_in_prompt:
            # The schema rides in `response_format` (see `_response_format`), so
            # the prompt only has to rule out the wrapping that json_schema mode
            # does not already rule out.
            full_system = (
                f"{system}\n\n"
                "Answer with a single JSON object and nothing else: no prose, "
                "no markdown, no code fences."
            )
        else:
            schema_text = json.dumps(schema.model_json_schema(), indent=2)
            full_system = (
                f"{system}\n\n"
                "You MUST respond with a single JSON object that conforms exactly to "
                "the following JSON Schema. No prose, no markdown, no code fences.\n\n"
                f"```\n{schema_text}\n```"
            )
        return [
            {"role": "system", "content": full_system},
            {"role": "user", "content": user},
        ]

    @staticmethod
    def _response_format(schema: type[T], shape: _Shape) -> dict | None:
        if shape.format != "json_schema":
            return {"type": shape.format} if shape.format else None
        # `strict` is what makes a provider constrain the tokens rather than
        # treat the schema as a hint. A provider that dislikes the schema under
        # strict mode answers 4xx naming `response_format`, which lands on the
        # fallback above, so the feature degrades instead of breaking.
        return {
            "type": "json_schema",
            "json_schema": {
                "name": schema.__name__,
                "schema": schema.model_json_schema(),
                "strict": True,
            },
        }

    def _build_client(self, timeout_s: float) -> httpx.AsyncClient:
        headers = {"User-Agent": self._user_agent, "Content-Type": "application/json"}
        if self._api_key:
            headers["Authorization"] = f"Bearer {self._api_key}"
        kwargs: dict = {
            "headers": headers,
            # Connecting gets half of a short budget, so that a host that never
            # answers is reported as unreachable and not as a slow model.
            "timeout": httpx.Timeout(timeout_s, connect=min(timeout_s / 2, 10.0)),
            "verify": tls_context(),
        }
        if self._transport is not None:
            kwargs["transport"] = self._transport
        return httpx.AsyncClient(**kwargs)

    async def _do_call(
        self,
        http: httpx.AsyncClient,
        messages: list[dict],
        schema: type[T],
        shape: _Shape,
        *,
        timeout_s: float,
        may_retry: bool = False,
    ) -> tuple[str, str]:
        """The answer's text and why it ended, within ``timeout_s`` in all."""
        body = {
            "model": self._model,
            "messages": messages,
            "stream": False,
        }
        response_format = self._response_format(schema, shape)
        if response_format is not None:
            body["response_format"] = response_format
        if self._temperature is not None:
            body["temperature"] = self._temperature
        deadline = asyncio.get_running_loop().time() + timeout_s
        try:
            # httpx bounds each read, so a provider that trickles bytes would
            # hold the book's lock and a generation slot without end.
            async with asyncio.timeout_at(deadline):
                url = f"{self._base_url}/chat/completions"
                r = await http.post(url, json=body)
                # Retry one explicit refusal, never an ambiguous transport failure.
                # Keep the same provider, quota reservation and time budget.
                # A rate limit (429) or an overload (Anthropic's 529) has to
                # name the wait: without one, asking again makes it worse.
                if may_retry and r.status_code in {429, 503, 529}:
                    wait = r.headers.get("Retry-After", "1" if r.status_code == 503 else "")
                    # Leave long waits and HTTP dates to a later manual attempt.
                    if wait in {"0", "1", "2", "3", "4", "5"}:
                        delay = max(1, int(wait))
                        if asyncio.get_running_loop().time() + delay < deadline:
                            await asyncio.sleep(delay)
                            r = await http.post(url, json=body)
        except TimeoutError as e:
            raise ProviderTimeout(f"no complete answer within {timeout_s:g} s") from e
        except httpx.ConnectTimeout as e:
            # The connect phase is capped at 10 s (see _build_client). Failing
            # there means the host never answered the handshake (firewall,
            # wrong port, provider down), not that the model is slow.
            # Issue #102.
            raise ProviderUnreachable(str(e)) from e
        except httpx.TimeoutException as e:
            raise ProviderTimeout(str(e)) from e
        except httpx.HTTPError as e:
            raise ProviderUnreachable(str(e)) from e

        if r.status_code >= 500:
            raise ProviderUnreachable(f"provider {r.status_code}", status_code=r.status_code)
        if r.status_code >= 400:
            message = f"provider {r.status_code}: {r.text[:200]}"
            if shape.format and _looks_like_mode_rejection(r.status_code, r.text):
                raise _ResponseFormatUnsupported(r.status_code, message)
            raise ProviderRejected(r.status_code, message)

        # Issue #102: a reverse proxy or a plain web server can answer 200 with a
        # page instead of the provider's JSON. Raising the parse error as a
        # ProviderError keeps that failure on the documented 502
        # provider_invalid_output path instead of escaping as a raw 500. The
        # body itself never reaches the message: a retry prompt cannot fix a
        # proxy, so this deliberately bypasses the malformed-output retry above.
        try:
            data = r.json()
        except ValueError as e:
            raise ProviderParseError("provider response body was not JSON") from e
        if not isinstance(data, dict):
            raise ProviderParseError("provider response body was not a JSON object")
        choices = data.get("choices") or []
        if not choices:
            raise ProviderParseError("no choices in provider response")
        message = choices[0].get("message") or {}
        reason = choices[0].get("finish_reason")
        finish = reason if isinstance(reason, str) and reason in _FINISH_REASONS else "other"
        if finish == "content_filter" or message.get("refusal"):
            # What the refusal says can quote the prompt, so it goes nowhere.
            raise ProviderRefused("provider refused to answer")
        content = message.get("content")
        if not isinstance(content, str):
            raise ProviderParseError("provider returned non-string message content")
        return content, finish

    @staticmethod
    def _parse(text: str, schema: type[T]) -> T:
        text = text.strip()
        # Without an enforced schema, models like to wrap the JSON in Markdown.
        fenced = _CODE_FENCE.fullmatch(text)
        return schema.model_validate_json(fenced[1] if fenced else text)
