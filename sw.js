const CACHE_NAME='montana-cover-cache-v1';
const SUPABASE_ORIGIN='https://srjfgyibqpttcsflkfqv.supabase.co';
const COVER_PATH='/storage/v1/object/sign/montana-portadas/';
const pending=new Map();

self.addEventListener('install',event=>{
  event.waitUntil(self.skipWaiting());
});

self.addEventListener('activate',event=>{
  event.waitUntil((async()=>{
    const names=await caches.keys();
    await Promise.all(names.filter(name=>name.startsWith('montana-cover-cache-')&&name!==CACHE_NAME).map(name=>caches.delete(name)));
    await self.clients.claim();
  })());
});

self.addEventListener('fetch',event=>{
  const request=event.request;
  if(request.method!=='GET'||request.destination!=='image')return;
  const url=new URL(request.url);
  if(url.origin!==SUPABASE_ORIGIN||!url.pathname.startsWith(COVER_PATH))return;

  // La ruta identifica la portada; se ignora el token firmado para reutilizar
  // la misma imagen aunque Supabase genere una URL firmada nueva.
  const cacheKey=new Request(url.origin+url.pathname,{method:'GET'});
  event.respondWith((async()=>{
    const cache=await caches.open(CACHE_NAME);
    const cached=await cache.match(cacheKey);
    if(cached)return cached;

    let task=pending.get(cacheKey.url);
    if(!task){
      task=(async()=>{
        const response=await fetch(request);
        if(response.ok||response.type==='opaque'){
          await cache.put(cacheKey,response.clone());
          const keys=await cache.keys();
          if(keys.length>500)await cache.delete(keys[0]);
        }
        return response;
      })().finally(()=>pending.delete(cacheKey.url));
      pending.set(cacheKey.url,task);
    }
    const response=await task;
    return response.clone();
  })());
});
