"""One TLS context for the clients this server builds per call.

httpx loads the whole CA bundle for each new client, on the event loop. The
clients stay separate, so no cookie or connection is shared between them.
"""

import ssl
from functools import lru_cache

import httpx


@lru_cache
def tls_context(*, trust_env: bool = True) -> ssl.SSLContext:
    """``trust_env`` as for the client: it decides whether SSL_CERT_FILE counts."""
    return httpx.create_ssl_context(trust_env=trust_env)
