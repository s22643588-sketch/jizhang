const VER='jizhang-v1.4.2';
/* 夥伴圖（img/pets/）：新增夥伴時把種類加進 PETS；有活角色專用圖（SPEC 的 live:true）的再加進 LIVE */
const PETS=['fox','dragon','cloud','pig'], LIVE=['fox'];
const IMG=[].concat(...PETS.map(p=>[1,2,3].map(s=>`./img/pets/${p}${s}.webp`)),...LIVE.map(p=>[1,2,3].map(s=>`./img/pets/live/${p}${s}.webp`)));
/* 金幣（img/coin/）與商店道具（img/items/） */
const UI_IMG=['./img/coin/coin_32.webp','./img/coin/coin_64.webp',...['food','snack_fire','snack_grass','snack_flying','snack_steel','stone'].map(k=>`./img/items/${k}.webp`)];
/* 成就獎牌（img/ach/，96px；256px 版本 App 沒用到，不預先快取）：新增成就時把 id 加進 ACH_IDS */
const ACH_IDS=['first','auto1','fixed1','streak3','streak7','streak30','n50','n100','n500','allcat','saver','evo1','evo2','hatch1','dex4','shiny','locked'];
UI_IMG.push(...ACH_IDS.map(k=>`./img/ach/${k}.webp`));
const CORE=['./','./index.html','./manifest.webmanifest','./icons/icon-192.png','./icons/icon-512.png','./icons/maskable-512.png',...IMG,...UI_IMG];
/* 安裝時一律向伺服器重拿（cache:'reload'），不吃瀏覽器 HTTP 快取：換圖沿用檔名時，才不會把舊圖存進新快取。
   reload 也會順便更新 HTTP 快取，之後背景更新拿到的也是新圖。 */
self.addEventListener('install',e=>{e.waitUntil(caches.open(VER).then(c=>c.addAll(CORE.map(u=>new Request(u,{cache:'reload'})))).then(()=>self.skipWaiting()));});
self.addEventListener('activate',e=>{e.waitUntil(caches.keys().then(ks=>Promise.all(ks.filter(k=>k!==VER).map(k=>caches.delete(k)))).then(()=>self.clients.claim()));});
self.addEventListener('fetch',e=>{
  const r=e.request;if(r.method!=='GET')return;
  const u=new URL(r.url);
  if(r.mode==='navigate'){
    // 先用網路拿最新版，離線就用快取
    e.respondWith(fetch(r).then(res=>{const cp=res.clone();caches.open(VER).then(c=>c.put('./index.html',cp));return res;}).catch(()=>caches.match('./index.html')));
    return;
  }
  if(u.origin===location.origin||/fonts\.(googleapis|gstatic)\.com$/.test(u.hostname)){
    e.respondWith(caches.match(r).then(hit=>{
      const net=fetch(r).then(res=>{if(res&&(res.ok||res.type==='opaque')){const cp=res.clone();caches.open(VER).then(c=>c.put(r,cp));}return res;}).catch(()=>hit);
      return hit||net;
    }));
  }
});
