const info={
 winter_coat_t1:['技術 1','耐寒 +8℃','はんてん','最初の雪道に。装備して寒さをやわらげよう。','薪 2','スクラップ 2'],
 winter_coat_t2:['技術 3','耐寒 +16℃','厚手ダウン','防寒着 T1 を強化。厳しい吹雪に備えよう。','薪 2','スクラップ 5','防寒着 T1 1'],
 kotatsu_trap:['技術 2','設置式','足止め','橋や門前で野盗や子分を誘い、眠らせる。','薪 3','スクラップ 2','防寒着 T1 1'],
 tonjiru:['料理 1','耐寒 +10℃','大鍋で調理','凍った仲間に使うとすぐに解凍できる。','雪中野菜 2','薪 1'],
 oden:['料理 2','耐寒 +12℃','大鍋で調理','熱々の具で HP と体温を回復。仲間の解凍にも。','雪中野菜 3','薪 1'],
 mochi_launcher:['技術 2','弾薬：つきたて餅','焼き餅弾対応','餅を撃ち出し、野盗や雪鬼の足を止める。','薪 2','スクラップ 4'],
 karakuri_snowman_kit:['技術 1','固定砲台','上限 2体','橋や門前に設置。お餅を発射して敵を足止め。','薪 2','スクラップ 3','つきたて餅 2'],
 rescue_dog_whistle:['技術 1','資材回収','上限 1体','氷漬けの仲間を助け、危険を吠えて知らせる。','薪 2','スクラップ 2','雪中野菜 2'],
 roasted_mochi:['料理 1','一度に 6発','大鍋で調理','熱々の強化弾。雪鬼に大きなダメージを与える。','つきたて餅 1','薪 1']
}
info.snow=['召喚',...info.karakuri_snowman_kit.slice(1)]
info.dog=['召喚',...info.rescue_dog_whistle.slice(1)]
// 標準設定。効果の | は語を分断しない改行位置で、固定・動的な表示に共用する。
const recipeInfo=[
 [1,"tonjiru","豚汁",1,1,"耐寒+10℃バフ。|氷漬け仲間への|右クリックで即時解凍",{"雪中野菜":2,"薪":1}],
 [1,"roasted_sweet_potato","焼き芋",1,2,"オフハンド所持で|耐寒+5℃。|食すと体温小回復",{"雪中野菜":1}],
 [1,"amazake","甘酒",1,1,"くしゃみ即時治癒・|短時間移動速度UP・|耐寒+6℃",{"雪中野菜":2}],
 [1,"nanakusa_gayu","七草粥",1,1,"体温+20・耐寒+7℃・|体力回復・短時間の再生能力",{"米":1,"雪中野菜":1}],
 [1,"grilled_fish","川魚の塩焼き",1,1,"体温+20・耐寒+5℃・|採掘速度上昇60秒",{"川魚":1,"薪":1}],
 [1,"kinoko_jiru","きのこ汁",1,1,"体温+25・耐寒+9℃・|暗視120秒・仲間の即時解凍",{"山きのこ":2,"薪":1}],
 [1,"yama_onigiri","山の幸おにぎり",1,3,"すばやく食べられ、|体温+10・耐寒+4℃・|体力小回復",{"米":2,"山きのこ":1}],
 [1,"kuma_kushi","熊肉の串焼き",1,2,"体温+15・耐寒+5℃・|攻撃力上昇30秒",{"熊肉":1,"薪":1}],
 [2,"oden","おでん",2,1,"HPと体温を大きく回復・|耐寒+12℃・即時解凍",{"雪中野菜":3,"薪":1}],
 [2,"ozoni","お雑煮",2,1,"体温+35・耐寒+11℃・|衝撃吸収・仲間の即時解凍",{"つきたて餅":1,"雪中野菜":1,"山きのこ":1}],
 [2,"ishikari_nabe","石狩鍋",2,1,"体温+45・耐寒+14℃・|体力回復・くしゃみ解除・|仲間の即時解凍",{"川魚":2,"雪中野菜":1,"薪":1}],
 [2,"kuma_nabe","熊鍋",2,1,"体温+50・耐寒+15℃・|体力回復・攻撃力上昇90秒・|くしゃみ解除・|仲間の即時解凍",{"熊肉":2,"雪中野菜":1,"薪":1}],
 [2,"supreme_nabe","極上鍋",3,1,"耐寒+18℃・体温全快・|HP回復・即時解凍",{"雪中野菜":2,"薪":1,"スクラップ":1}],
 [2,"yosenabe","寄せ鍋",3,1,"自分と8ブロック以内の|行動可能な仲間に体温+60・|耐寒+16℃。|仲間の即時解凍にも使える",{"川魚":1,"山きのこ":1,"雪中野菜":1,"米":1}],
 [2,"fresh_mochi","つきたて餅",1,8,"お餅ランチャーの|弾薬（8個）",{"雪中野菜":1,"薪":1}],
 [2,"roasted_mochi","焼き餅弾",1,6,"熱々の焼き餅弾|（追加ダメージ・|野盗の資材確定ドロップ・|対雪鬼高火力）",{"つきたて餅":1,"薪":1}],
 [2,"zunda_mochi","ずんだ餅弾",1,3,"ずんだ餅弾（着弾地点に|足止め＋持続ダメージの|ずんだエリアを展開）",{"つきたて餅":2,"雪中野菜":1}]
]
const book=document.body.id==='recipes'
const pageNo=location.search==='?page=2'?2:1
const recipeSampleStock={雪中野菜:2,薪:1,米:1,川魚:1}
if(book){
 document.querySelectorAll('nav button')[pageNo-1].classList.add('hot')
 const grid=document.querySelector('.grid')
 grid.querySelector('h2').textContent=pageNo===1?'ふだんの料理　1 / 2':'ごちそう・お餅弾　2 / 2'
 for(const [page,id,name] of recipeInfo){
  if(page!==pageNo)continue
  grid.insertAdjacentHTML('beforeend',`<button aria-pressed="false" data-ui-action="pick_${id}" data-ui-hover="${id}" aria-label="${name}">${name}</button>`)
 }
}
function recipePanel(id,hover){
 const [,,name,lv,amount,desc,cost]=recipeInfo.find(r=>r[1]===id)
 const rows=Object.entries(cost)
 const sources={雪中野菜:'野盗',薪:'原木採取',スクラップ:'野盗',川魚:'野盗',米:'野盗',山きのこ:'裏山伐採',熊肉:'冬熊',つきたて餅:'臼・大鍋'}
 const slot=(key,val,align='left')=>`<span data-ui-slot="${key}" data-align="${align}" data-sample="${val}"></span>`
 const title=`${name} ×${amount}`
 const lines=desc.split('|')
 const locked=lv>1
 const action=document.querySelector('[data-ui-slot="action"]')
 const missing=rows.some(([item,n])=>(recipeSampleStock[item]||0)<n)
 action.dataset.sample=locked?'Lv不足':missing?'素材不足':'鍋に入れる'
 action.classList.toggle('blocked',locked||missing)
 document.querySelector('article').innerHTML=`
 <div class="book-name">${hover?title:slot('dish',title,'center')}</div>
 <div class="hero" data-ui-avoid="料理の挿絵" data-gap="4">${icon(id)}</div>
 <div class="rank${locked&&!hover?' locked':''}">${hover?`料理Lv.${lv}で解放`:slot('level',`料理Lv.${lv}で解放${locked?'（現Lv.1）':' ✓'}`)}</div>
 <div class="effect">${[0,1,2,3].map(i=>hover?`<span>${lines[i]||''}</span>`:slot('effect'+i,lines[i]||'')).join('')}</div>
 <div class="book-rule" data-ui-avoid="素材の罫線" data-gap="4"></div>
 <div class="book-materials">
 <div class="book-material-head" data-ui-avoid="素材の見出し"><span>必要素材</span><span>主な入手先</span><span>${hover?'必要数':'所持/必要'}</span></div>
 ${[0,1,2,3].map(i=>{
  const [item,n]=rows[i]||['',0]
  const source=sources[item]||''
  const have=recipeSampleStock[item]||0
  return `<div class="book-material-row${have<n?' missing':''}">${hover?`<span>${item}</span><span>${source}</span><span>${n||''}</span>`:
   slot('material'+i,item)+slot('source'+i,source)+slot('count'+i,n?`${have}/${n}`:'','right')}</div>`
 }).join('')}</div>`
}
function panel(n,hover=false){
 const id=n.dataset.uiHover
 if(book)return recipePanel(id,hover)
 const [lv,c,d,desc,...cost]=info[id]
 const slot=(key,val)=>`<span data-ui-slot="${key}" data-align="${key.startsWith('material')?'left':'right'}" data-sample="${val}"></span>`
 document.querySelector('article').innerHTML=`<div class="hero">${n.textContent} <small>[${lv.replace(' ','Lv.')}]</small>${icon(id)}</div>
 <div class="traits">${c}　/　${d}</div><p>${desc}</p>
 <div class="needs">必要素材${hover?'':slot('level',lv==='召喚'?'':'Lv 3')}
 ${[0,1,2].map(i=>`<div>${hover?(cost[i]||''):slot('material'+i,cost[i]?.split(' ').slice(0,-1).join(' ')||'')+slot('count'+i,cost[i]?'✓ '+cost[i].split(' ').at(-1)+'/'+cost[i].split(' ').at(-1):'')}</div>`).join('')}</div>`
}
for(const n of document.querySelectorAll('[data-ui-hover]')){
 const label=document.createElement('span')
 label.textContent=n.textContent
 n.replaceChildren(label)
 n.insertAdjacentHTML('afterbegin',icon(n.dataset.uiHover))
 if(book){
  const id=n.dataset.uiHover
  const [,,,lv,,,cost]=recipeInfo.find(row=>row[1]===id)
  const locked=lv>1
  const ready=Object.entries(cost).every(([item,need])=>(recipeSampleStock[item]||0)>=need)
  const mark=locked?'🔒':ready?'✓':''
  label.className='tile-name'
  label.dataset.uiAvoid=`${id} の品名`
  n.querySelector('img').dataset.uiAvoid=`${id} のアイコン`
  n.insertAdjacentHTML('beforeend',`<span class="tile-badge${locked?' locked':''}" data-ui-slot="badge_${id}" data-align="center" data-sample="${mark}"></span>`)
 }
 n.onclick=()=>{document.querySelectorAll('[aria-pressed]').forEach(b=>b.setAttribute('aria-pressed',String(b===n)));panel(n)}
}
document.querySelector(book?(pageNo===1?'[data-ui-hover="tonjiru"]':'[data-ui-hover="yosenabe"]'):'[data-ui-hover="mochi_launcher"],[data-ui-hover="snow"]')?.click()
document.body.classList.add('sample')
