"""Request-scoped logging context for quinio-server.

The request_id ContextVar is set by RequestIDMiddleware on every inbound HTTP
request and read by RequestIdLogFilter to inject the ID into structured logs.
Stays empty string outside of an HTTP request (e.g. startup, shutdown).
"""

from __future__ import annotations

import logging
from contextvars import ContextVar

# Empty string default makes it safe to read outside a request without raising.
request_id_var: ContextVar[str] = ContextVar("request_id", default="")


LOG_FORMAT = "%(asctime)s %(levelname)s %(name)s [%(request_id)s] %(message)s"


class RequestIdLogFilter(logging.Filter):
    """Inject the current request_id into every log record.

    IMPORTANT: attach to HANDLERS, not to loggers. Logger-level filters do
    NOT apply to records propagated up from child loggers — only to records
    logged directly to that logger. The production wiring is
    `configure_logging`; mirror it in tests by adding the filter to
    `caplog.handler` or to your own handler instance.
    """

    def filter(self, record: logging.LogRecord) -> bool:
        record.request_id = request_id_var.get()
        return True


def configure_logging(level: str) -> None:
    """Print time, level and request id on every line of the root logger.

    Handlers someone else installed keep their format and also get the id. Safe
    to call more than once.
    """
    logging.basicConfig(level=level, format=LOG_FORMAT)
    for handler in logging.getLogger().handlers:
        if not any(isinstance(f, RequestIdLogFilter) for f in handler.filters):
            handler.addFilter(RequestIdLogFilter())
