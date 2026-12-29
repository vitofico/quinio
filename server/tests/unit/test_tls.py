import asyncio
import ssl

from quinio_server.core import tls
from quinio_server.core.ai.client import AIClient
from quinio_server.core.catalog_proxy import UpstreamError, open_upstream


async def test_the_ca_bundle_is_loaded_once_for_many_requests(monkeypatch):
    load, loaded = ssl.create_default_context, []

    def counted(*args, **kwargs):
        loaded.append(kwargs)
        return load(*args, **kwargs)

    async def unresolved(host, port):
        return []

    monkeypatch.setattr(ssl, "create_default_context", counted)
    tls.tls_context.cache_clear()
    for _ in range(2):
        try:
            await open_upstream(
                "https://books.example.org",
                same_origin=lambda url: True,
                headers={},
                authorization=None,
                allow_private=False,
                resolver=unresolved,
            )
        except UpstreamError:
            pass
    ai = AIClient(base_url="https://ai.example.org", api_key=None, model="m")
    await asyncio.gather(*(ai._build_client(5).aclose() for _ in range(2)))
    # One for the catalogs, which ignore the environment, and one for the rest.
    assert len(loaded) == 2
