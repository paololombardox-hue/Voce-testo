// Service worker: funzionamento offline + ricezione dei vocali condivisi da WhatsApp.
const APP = 'vt-app-v4';
const FILES = ['./', './index.html', './worker.js', './manifest.json', './icon-192.png', './icon-512.png'];

self.addEventListener('install', (e) => {
  e.waitUntil(caches.open(APP).then((c) => c.addAll(FILES)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', (e) => {
  e.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(keys.filter((k) => k.startsWith('vt-app-') && k !== APP).map((k) => caches.delete(k))))
      .then(() => self.clients.claim())
  );
});

self.addEventListener('fetch', (e) => {
  const url = new URL(e.request.url);

  // Condivisione da un'altra app (Android)
  if (e.request.method === 'POST' && url.pathname.endsWith('/share-target')) {
    e.respondWith((async () => {
      const form = await e.request.formData();
      const file = form.get('audio');
      const text = [form.get('title'), form.get('text')].filter(Boolean).join('\n');
      const c = await caches.open('vt-share');
      if (file && typeof file !== 'string') {
        await c.put('shared-file', new Response(file, { headers: { 'content-type': file.type || 'audio/ogg', 'x-name': encodeURIComponent(file.name || 'vocale.opus') } }));
      } else if (text) {
        await c.put('shared-text', new Response(text));
      }
      return Response.redirect('./?shared=1', 303);
    })());
    return;
  }

  // File dell'app: prima la rete, poi la cache (così gli aggiornamenti arrivano subito)
  if (e.request.method === 'GET' && url.origin === location.origin) {
    e.respondWith(
      fetch(e.request)
        .then((r) => { const copy = r.clone(); caches.open(APP).then((c) => c.put(e.request, copy)); return r; })
        .catch(() => caches.match(e.request, { ignoreSearch: true }))
    );
  }
});
