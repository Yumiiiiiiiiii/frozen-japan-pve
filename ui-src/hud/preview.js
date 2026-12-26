const svg = paths => '<svg viewBox="0 0 24 24" stroke-linejoin="round" stroke-linecap="round">'+paths+'</svg>'
const fire=svg('<path fill="#ff662d" stroke="#a6361b" d="M10 1Q18 4 17 11L20 7C30 27 -4 29 4 7L7 10Q12 6 10 1Z"/><path fill="#ffdc59" d="M12 8C30 24 -5 25 12 8"/><path stroke="#673317" fill="none" d="M9 14v1m6-1v1m-5 2q2 2 4 0"/>')
const clock=svg('<circle cx="12" cy="12" r="10" stroke="#925925" stroke-width="2" fill="#fffbf2"/><path stroke="#925925" stroke-width="2" d="M12 5v7l5 3" fill="none"/>')
const thermometer=svg('<path fill="white" stroke="#3b6d94" stroke-width="1.5" d="M8 14V5a3 3 0 0 1 6 0v9a5 5 0 1 1-6 0M17 6h3m-3 4h2"/><path stroke="#f05a28" stroke-width="3" d="M11 9v9"/><circle cx="11" cy="18" r="3.2" fill="#f05a28"/>')
const pin=svg('<path fill="currentColor" fill-rule="evenodd" d="M12 23Q3 13 3 10a9 9 0 0 1 18 0q0 3-9 13M8 10a4 4 0 1 0 8 0 4 4 0 1 0-8 0"/>')
const snow='<svg class="snow" viewBox="0 0 56 9"><path fill="white" stroke="#89bddc" d="M0 9Q0 0 8 0H55Q50 6 38 4T19 5Q14 7 10 5T0 9"/></svg>'
const star=svg('<path fill="#ffd24c" stroke="#af6415" stroke-width="1.5" d="M12 1l4 7 7 1-5 6 1 7-7-3-7 3 1-7-5-6 7-1Z"/>')
const flake=svg('<g stroke="#5498bc" stroke-width="2">'+[0,60,120,180,240,300].map(a=>'<path transform="rotate('+a+' 12 12)" fill="none" d="M12 12V1M8 4l4 3 4-3"/>').join('')+'</g>')
const alertIcon=svg('<path fill="#ffd24c" stroke="#9d2915" d="M12 1L23 22H1Z"/><path stroke="#a33824" stroke-width="3" d="M12 9v5m0 4v.1"/>')
const icons=[
 svg('<path stroke="#704125" stroke-width="4" d="M3 21L18 6M21 21L6 6"/><path stroke="#556677" stroke-width="5" d="M3 9L9 3M15 3l6 6"/>'),
 svg('<path fill="#af5034" d="M12 1l12 21H0Z"/><path stroke="white" stroke-width="2" d="M12 9v5m0 4v.1"/>'),
 svg('<g fill="white" stroke="#36506a"><circle cx="12" cy="16" r="7"/><circle cx="12" cy="7" r="6"/></g><path stroke="#df432b" stroke-width="3" d="M6 12h12v5"/><path stroke="#273e52" stroke-width="2" d="M10 6h.1M14 6h.1M12 17h.1"/>'),
 svg('<path stroke="#734325" fill="#e8a55c" d="M2 14L3 1l6 5h6l6-5 1 13q-9 17-20 0"/><ellipse fill="white" cx="12" cy="16" rx="7" ry="5"/><path stroke="#4a3423" stroke-width="3" d="M8 11h.1m8 0h.1M11 15h2"/>'),
 svg('<path fill="#5297c1" d="M13 1A11 11 0 1 0 23 15Q7 17 13 1"/>'),star]
const parts={}
function part(name,w,h,asc,html='',css='',style=''){
 const el=document.createElement('div')
 el.dataset.part=name
 el.dataset.ascent=asc
 el.className=name+' '+css
 el.style.cssText='width:'+w+'px;height:'+h+'px;'+style
 el.innerHTML=html
 parts[name]=el
 document.body.append(el)
}
const at=(x,h,art)=>'<div style="position:absolute;left:'+x+'px;height:'+h+'px">'+art+'</div>'
part('top',288,19,10,snow+at(1,8,flake)+at(6,15,fire)+'<b>大囲炉裏</b>'+at(163,10,clock)+at(211,13,thermometer)+at(281,5,flake),'plate')
;['師走','正月','節分','立春'].forEach((v,i)=>part('stage_'+['shiwasu','shogatsu','setsubun','risshun'][i],38,20,10,'<div>'+(i<3?'<small>第'+(i+1)+'節</small>':'')+'<span>'+v+'</span></div>','stage'))
part('warning',288,16,10,at(8,11,alertIcon)+at(267,11,alertIcon))
part('alert',116,16,10,at(7,11,alertIcon),'warning')
part('event',288,16,10,at(8,11,flake)+at(267,11,flake),'plate')
part('action',276,20,11,'','plate')
part('hp',84,4,-2,'','gauge')
part('heat',116,4,-2,'','gauge')
part('thaw',116,4,-2,'','gauge')
part('repair',130,4,4,'','gauge')
part('celsius',10,8,7,'℃')
for(const [id,label,color] of [['safe','安全','#269971'],['caution','注意','#ffd24c'],['warning_badge','危険','#dc392c'],['critical','危険','#b42724'],['critical_flash','危険','#ff5739'],['frozen','氷漬け','#357da9']])
 part(id,34,11,10,label,'pill','--tint:'+color+(id==='caution'?';--fg:#4a3423':''))
for(const id of ['fresh','roasted'])
 part(id,16,16,10,'<img style="width:100%;image-rendering:pixelated" src="../../resourcepack/assets/winter/textures/item/'+id+'_mochi.png">')
part('side_title',156,14,12,snow+star+'【防衛状況】'+star,'side')
part('side_pad',156,9,7,'','side')
part('side_gap',156,9,7,'','side')
;['repair','damage','snow','dog','sleep','goal'].forEach((id,i)=>part('side_'+id,156,i===5?12:9,7,icons[i]+['修復資材','破損箇所','カラクリ雪だるま','救助犬','就寝','目標'][i],'side'))
for(const [id,label,title,color] of [
 ['base_town','拠点','山麓の町（拠点）','#3dc48c'],['mountain','雪山','雪山エリア','#7cc3e8'],
 ['bridge_river','大橋','凍河の大橋','#4da6ff'],['city','市街地','凍てついた市街地','#f05a28'],['field','雪原','雪原','#94a3b8'],
 ['cave','洞窟','極寒の採掘洞窟','#a78bfa']]){
 part('zone_'+id,31,11,7,at(1,7,pin)+label,'pill','padding-left:6px;--tint:'+color+';--fg:#182d34')
 part('side_zone_'+id,156,9,7,pin+'現在地：'+title,'side location','--tint:'+color)
}
part('action_warm',316,20,11,'','plate')
part('warmer',34,11,9,at(3,8,fire),'pill','--tint:#ffd27c')
part('beans',16,16,10,'<img style="width:100%;image-rendering:pixelated" src="../../resourcepack/assets/winter/textures/item/roasted_beans.png">')
if(!location.search){
 document.body.replaceChildren()
 document.body.className='sample'
 function put(id,x,y,fill){
  const el=parts[id]?.cloneNode(true)??document.createElement('span')
  if(!parts[id])el.textContent=id
  el.style.left=x+'px'
  el.style.top=(y+7-Number(el.dataset.ascent??7))+'px'
  if(fill)el.style.setProperty('--fill',fill+'%')
  document.body.append(el)
  return el
 }
 put('top',176,10);put('hp',205,10,85);put('stage_shogatsu',298,10)
 put('840/1000',245,10);put('03:42',351,12);put('-18℃',400,12);put('zone_base_town',430,10)
 put('alert',262,29);put('野盗接近中！',298,29).style.color='white'
 put('side_title',480,105);put('side_pad',480,114);put('side_zone_base_town',480,123)
 ;['repair','damage','snow','dog','sleep','goal'].forEach((id,i)=>{
  const y=141+i*18
  put(i===1?'side_pad':'side_gap',480,y-9);put('side_'+id,480,y)
  put(['24/50','0','1/2','1/1','2/4人','大囲炉裏を守ろう'][i],0,y).style.cssText='right:12px;top:'+y+'px'
 })
 put('repair',498,150,50)
 put('action',182,308);put('体温 78%',192,308);put('heat',192,308,80);put('safe',274,308);put('fresh',319,308);put('餅弾 ×12',338,308)
}
