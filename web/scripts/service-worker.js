// Generated worker constants describe only files produced by the web build.
const PREFIX = "quire-public-shell-";
const CACHE = PREFIX + "__BUILD_HASH__";
const PUBLIC_PATHS = __PUBLIC_PATHS__;
const PUBLIC = new Set(PUBLIC_PATHS);
const INDEX = "/quire/index.html";
// "/" when this host serves the reader at its root, otherwise "/quire/".
const HOME = new URL(self.registration.scope).pathname;
// How long a page load waits for the network before the cached shell opens.
const STALL_MS = 4000;
// The build puts a content hash in these names, so the same name is the same file.
const HASHED = /^\/quire\/assets\/.+-[\w-]{8}\.\w+$/;

function cached(path) {
  return caches.open(CACHE).then((cache) => cache.match(path)).catch(() => undefined);
}

self.addEventListener("install", (event) => {
  event.waitUntil((async () => {
    const cache = await caches.open(CACHE);
    const earlier = await Promise.all((await caches.keys())
      .filter((key) => key.startsWith(PREFIX) && key !== CACHE).map((key) => caches.open(key)));
    async function unchanged(path) {
      if (!HASHED.test(path)) return undefined;
      for (const build of earlier) {
        const response = await build.match(path);
        if (response?.headers.get("X-Quire-Public-Asset") === "1") return response;
      }
    }
    const responses = await Promise.all(PUBLIC_PATHS.map(async (path) => {
      const kept = await unchanged(path);
      if (kept) return [path, kept];
      const request = new Request(path, { credentials: "omit", cache: "reload", redirect: "error" });
      const response = await fetch(request);
      if (!response.ok || response.headers.get("X-Quire-Public-Asset") !== "1") {
        throw new Error(`Quire shell unavailable: ${path}`);
      }
      return [path, response];
    }));
    await Promise.all(responses.map(([path, response]) => cache.put(path, response)));
    // The browser activates an update after existing tabs close. Editors stay intact.
  })());
});

self.addEventListener("activate", (event) => {
  event.waitUntil((async () => {
    const previous = (await caches.keys()).filter(key => key.startsWith(PREFIX) && key !== CACHE);
    // Keep one previous public build during the transition, bounded to two caches.
    for (const key of previous.slice(0, -1)) await caches.delete(key);
    await self.clients.claim();
  })());
});

self.addEventListener("fetch", (event) => {
  const { request } = event;
  const url = new URL(request.url);
  if (request.method !== "GET" || url.origin !== self.location.origin ||
      !(url.pathname.startsWith("/quire/") || url.pathname === HOME) ||
      request.headers.has("Authorization")) return;

  if (request.mode === "navigate" &&
      url.pathname !== "/quire/assets" &&
      !url.pathname.startsWith("/quire/assets/") &&
      !/^\/quire\/v\d+(?:\/|$)/i.test(url.pathname) &&
      !url.pathname.split("/").some((segment) => segment.includes("."))) {
    const shell = cached(INDEX);
    const answer = (async () => {
      try {
        const response = await fetch(request);
        // Respect an operator disabling the Web mount while preserving this
        // worker's build for successful navigations until its clients close.
        if (!response.ok || response.headers.get("X-Quire-Public-Asset") !== "1") return response;
        return (await shell) ?? response;
      } catch {
        return (await shell) ?? Response.error();
      }
    })();
    // A connection that is up but silent opens the cached shell; without one, keep waiting.
    const stalled = new Promise((resolve) => setTimeout(resolve, STALL_MS))
      .then(() => shell).then((kept) => kept ?? answer);
    event.respondWith(Promise.race([answer, stalled]));
  } else if (!url.search && PUBLIC.has(url.pathname) &&
      // The version shown is the one of the build that is running, not the one the server has now.
      (url.pathname.startsWith("/quire/assets/") || url.pathname === "/quire/version.json")) {
    event.respondWith((async () => {
      return (await cached(url.pathname)) ?? fetch(request);
    })());
  }
});

// Verify the active build, even while a newer worker is waiting.
self.addEventListener("message", event => {
  if (event.data?.type !== "check-offline" || !event.ports[0]) return
  event.waitUntil((async () => {
    const cache = await caches.open(CACHE)
    const paths = new Set((await cache.keys()).map(request => new URL(request.url).pathname))
    event.ports[0].postMessage(PUBLIC_PATHS.every(path => paths.has(path)))
  })().catch(() => event.ports[0].postMessage(false)))
})
