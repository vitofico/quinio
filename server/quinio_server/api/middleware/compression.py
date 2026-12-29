"""Compress the web app and the sync answers for clients that accept gzip."""

from starlette.datastructures import MutableHeaders
from starlette.middleware.gzip import GZipMiddleware
from starlette.types import ASGIApp, Message, Receive, Scope, Send

# Only text the server produces itself. Sign-in answers, books, conversions,
# catalog pages and streams pass through as they are.
_PREFIXES = ("/quire/", "/sync/v1/", "/library/v1/")


class CompressionMiddleware:
    """Gzip answers over 1 KB under the listed paths.

    It must be the innermost middleware: the others pass a body on as a stream,
    which hides its size.
    """

    def __init__(self, app: ASGIApp) -> None:
        self.app = app
        self.gzip = GZipMiddleware(app, minimum_size=1024, compresslevel=6)

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http" or not (
            scope["path"] == "/" or scope["path"].startswith(_PREFIXES)
        ):
            await self.app(scope, receive, send)
            return

        async def send_compressed(message: Message) -> None:
            if message["type"] == "http.response.start":
                headers = MutableHeaders(raw=message["headers"])
                if "content-encoding" in headers:
                    # Byte ranges and a strong ETag describe the original file.
                    # A client must not resume a compressed copy from it.
                    del headers["Accept-Ranges"]
                    etag = headers.get("etag")
                    if etag and not etag.startswith("W/"):
                        headers["ETag"] = f"W/{etag}"
            await send(message)

        await self.gzip(scope, receive, send_compressed)
