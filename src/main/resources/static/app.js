'use strict';
const $ = id => document.getElementById(id);
const labels = {gmv:'成交额',order_count:'订单量',avg_order_amount:'客单价',refund_rate:'退款率',refund_orders:'退款单量',after_sale_orders:'售后单量',refund_amount:'退款金额',refund_completion_rate:'退款完成率',active_buyers:'下单买家数'};
const dimensions = {none:'合计（不分组）',day:'按天',month:'按月',city:'按城市',after_sale_reason:'按售后原因',buyer_level:'按买家分层'};
const allowed = {gmv:['none','day','month','city'],order_count:['none','day','month','city'],avg_order_amount:['none','day','month','city'],refund_rate:['none','day','month','city'],refund_orders:['none','day','month','city'],after_sale_orders:['none','day','month','city','after_sale_reason'],refund_amount:['none','day','month','city','after_sale_reason'],refund_completion_rate:['none','day','month','city','after_sale_reason'],active_buyers:['none','day','month','city','buyer_level']};
let session = null, busy = false;
function dayOffset(value, days) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value || '')) throw new Error('请选择完整日期。');
  const date = new Date(value + 'T00:00:00Z');
  if (!Number.isFinite(date.getTime()) || date.toISOString().slice(0,10)!==value) throw new Error('日期无效。');
  date.setUTCDate(date.getUTCDate()+days); return date.toISOString().slice(0,10);
}
function cnDate(value) { const [y,m,d]=value.split('-').map(Number);return `${y}年${m}月${d}日`; }
function notice(text) { $('notice').textContent=text;$('notice').hidden=!text; }
function setBusy(value) { busy=value;document.querySelectorAll('button').forEach(b=>b.disabled=value);$('connection-note').textContent=value?'正在处理，请稍候…':'确认前不会执行 SQL'; }
async function request(path, body) {
  const response=await fetch(path,{method:body===undefined?'GET':'POST',headers:{'Content-Type':'application/json'},body:body===undefined?undefined:JSON.stringify(body)});
  let data;try{data=await response.json();}catch{data={};}
  if (!response.ok) { const error=new Error(response.status===409?'这张确认卡已失效，已刷新最新状态。':response.status===400?'当前操作不适用，请核对输入和会话状态。':'服务暂时不可用，请检查后端日志后重试。');error.status=response.status;throw error; }
  return data;
}
async function perform(action) {
  if (busy) return;setBusy(true);notice('');
  try { await action(); }
  catch(error) {
    if(error.status===409 && session) {try{session=await request('/sessions/'+encodeURIComponent(session.id));render();}catch{/* 保留原错误供用户处理。 */}}
    notice(error.message);
  } finally {setBusy(false);}
}
function selectedDimensions() {
  const values=[...$('dimension').selectedOptions].map(option=>option.value).filter(value=>value!=='none');
  return [...new Set(values)].slice(0,2);
}
function updateDimensions() {
  const metric=$('metric').value;
  const previous=selectedDimensions().filter(key=>allowed[metric].includes(key));
  $('dimension').replaceChildren(...allowed[metric].filter(key=>key!=='none').map(key=>new Option(dimensions[key],key)));
  for(const option of $('dimension').options) option.selected=previous.includes(option.value);
  if(!previous.length&&$('dimension').options.length) $('dimension').options[0].selected=true;
}
function buildQuestion() {
  const metric=$('metric').value, start=$('start').value, end=$('end').value, groups=selectedDimensions();
  dayOffset(start,0);dayOffset(end,0);if(start>end) throw new Error('结束日期不能早于开始日期。');
  const period=start===end?cnDate(start):`${cnDate(start)}至${cnDate(end)}`;
  const phrasing={gmv:'成交额，成交订单实付金额',order_count:'订单量，成交订单笔数',avg_order_amount:'客单价，成交额除以成交单数',refund_rate:'退款率，退款单量除以成交单量',refund_orders:'退款单量，当日发起退款的订单笔数',after_sale_orders:'售后单量，按售后原因归集的售后单量',refund_amount:'退款金额，售后单申请退款金额合计',refund_completion_rate:'退款完成率，审批通过量除以售后单量',active_buyers:'下单买家数，区间内下过单的去重买家'};
  const label=groups.length?`${groups.map(key=>dimensions[key]).join('、')}统计`:'汇总';
  $('question').value=`${period}，${label}${phrasing[metric]}。`;
}
function unit(metric) {
  if (['gmv','avg_order_amount','refund_amount'].includes(metric)) return '金额单位：元';
  if (['refund_rate','refund_completion_rate'].includes(metric)) return '比例（0—1）';
  if (metric==='active_buyers') return '数量单位：人';
  return '数量单位：单';
}
function entry(key,value) {const row=document.createElement('div'),dt=document.createElement('dt'),dd=document.createElement('dd');dt.textContent=key;dd.textContent=value;row.append(dt,dd);return row;}
function render() {
  $('empty-state').hidden=!!session;$('session-view').hidden=!session;$('result-panel').hidden=true;
  if(!session){$('stage-badge').textContent='等待提问';return;}
  localStorage.setItem('ride.session',session.id);
  const stages={confirm:'待确认',clarify:'待补充',executing:'执行中',done:'已完成',cancelled:'已取消',reject:'不支持',error:'处理失败'};
  $('stage-badge').textContent=stages[session.stage]||'处理中';$('reason').textContent=session.reason||'';
  const plan=session.decision?.plan, card=$('plan-card');card.replaceChildren();
  if(plan){
    let end=plan.end;if(end && plan.end_inclusive===false) end=dayOffset(end,-1);
    const groupText=(plan.dimensions&&plan.dimensions.length)?plan.dimensions.map(key=>dimensions[key]).join('、'):'合计（不分组）';
    card.append(entry('指标口径',labels[plan.metric]||'待选择'),entry('时间范围',plan.start&&end?`${plan.start} 至 ${end}（含末日）`:'待补充'),entry('分组',groupText),entry('单位',unit(plan.metric)));
    if(plan.city)card.append(entry('城市',plan.city));
    if(plan.cities&&plan.cities.length)card.append(entry('多城市',plan.cities.join('、')));
  }
  $('warnings').replaceChildren(...(session.warnings||[]).map(text=>{const li=document.createElement('li');li.textContent=text;return li;}));
  $('confirm-actions').hidden=!['confirm','clarify'].includes(session.stage);$('confirm').hidden=session.stage!=='confirm';$('clarify-form').hidden=session.stage!=='clarify';
  $('edit-panel').hidden=!['confirm','clarify'].includes(session.stage);
  const missing=session.decision?.missing_fields||[];
  $('choice-metric-label').hidden=!missing.includes('metric');$('choice-dates').hidden=!missing.includes('date');
  $('choice-start').required=missing.includes('date');$('choice-end').required=missing.includes('date');
  if(session.stage==='clarify') {
    $('choice-metric').value=plan?.metric||'gmv';
    $('choice-start').value=plan?.start||$('start').value;
    $('choice-end').value=plan?.end?(plan.end_inclusive===false?dayOffset(plan.end,-1):plan.end):$('end').value;
    if(missing.some(key=>!['metric','date'].includes(key))) $('edit-panel').open=true;
  }
  $('session-meta').textContent=`会话 ${session.id.slice(0,8)} · 确认卡版本 ${session.revision}`;
  if(session.stage==='done') renderResults();
}
function renderResults() {
  $('result-panel').hidden=false;
  const plan=session.decision.plan, rows=session.rows||[], dims=plan.dimensions||[];
  $('result-unit').textContent=unit(plan.metric);
  const host=$('results');host.replaceChildren();
  if(!rows.length){const p=document.createElement('p');p.textContent='这个时间范围内没有记录。';host.append(p);return;}
  const table=document.createElement('table'),head=document.createElement('thead'),tr=document.createElement('tr');
  for(const text of [...dims.map(key=>dimensions[key]),'数值']){const th=document.createElement('th');th.scope='col';th.textContent=text;tr.append(th);}head.append(tr);table.append(head);
  const body=document.createElement('tbody');
  for(const row of rows){const tr=document.createElement('tr');for(const value of row){const td=document.createElement('td');td.textContent=value===null?'—':String(value);tr.append(td);}body.append(tr);}table.append(body);host.append(table);
}
async function respond(payload) {const snapshot=session;if(!snapshot)throw new Error('请先提问。');session=await request('/sessions/'+encodeURIComponent(snapshot.id)+'/respond',{revision:snapshot.revision,...payload});render();}
$('metric').addEventListener('change',updateDimensions);
$('build-question').addEventListener('click',()=>{try{buildQuestion();notice('');}catch(e){notice(e.message);}});
$('question-form').addEventListener('submit',event=>{event.preventDefault();perform(async()=>{const question=$('question').value.trim();if(!question)throw new Error('请填写问题。');session=await request('/sessions',{question});render();});});
$('confirm').addEventListener('click',()=>perform(()=>respond({action:'confirm'})));
$('cancel').addEventListener('click',()=>perform(()=>respond({action:'cancel'})));
$('reply-form').addEventListener('submit',event=>{event.preventDefault();perform(async()=>{const text=$('reply').value.trim();if(!text)throw new Error('请填写补充内容。');await respond({action:'reply',text});$('reply').value='';});});
$('clarify-form').addEventListener('submit',event=>{event.preventDefault();perform(async()=>{
  const missing=session.decision.missing_fields,choice={};
  if(missing.includes('metric')){if($('choice-metric').value==='other'){$('edit-panel').open=true;$('reply').focus();throw new Error('请在“重新描述”中填写你的口径。');}choice.metric=$('choice-metric').value;}
  if(missing.includes('date')){const start=$('choice-start').value,end=$('choice-end').value;dayOffset(start,0);if(start>end)throw new Error('结束日期不能早于开始日期。');choice.start=start;choice.end=dayOffset(end,1);}
  if(!Object.keys(choice).length)throw new Error('请在“重新描述”中补充所需条件。');await respond({action:'choose',choice});
});});
$('new-session').addEventListener('click',()=>{session=null;localStorage.removeItem('ride.session');notice('');render();});
document.querySelectorAll('nav a[href^="#"]').forEach(link=>link.addEventListener('click',event=>{
  const target=document.querySelector(link.getAttribute('href'));
  if(!target)return;
  event.preventDefault();
  target.scrollIntoView({behavior:'smooth',block:'start'});
  document.querySelectorAll('nav a').forEach(item=>item.classList.toggle('active',item===link));
}));
const examples={gmv:['gmv','day','2026-08-01','2026-08-31'],refund_rate:['refund_rate','city','2026-08-01','2026-08-31'],after_sale_orders:['after_sale_orders','after_sale_reason','2026-08-01','2026-08-31']};
document.querySelectorAll('[data-example]').forEach(button=>button.addEventListener('click',()=>{const[m,d,s,e]=examples[button.dataset.example];$('metric').value=m;updateDimensions();for(const option of $('dimension').options) option.selected=option.value===d;$('start').value=s;$('end').value=e;buildQuestion();$('question').focus();}));
$('download').addEventListener('click',()=>{
  const escape=value=>{if(value===null||value===undefined)return'';if(typeof value==='number')return String(value);const s=String(value);if(/^[=+@-]/.test(s))return"'"+s;return/[",\r\n]/.test(s)?'"'+s.replaceAll('"','""')+'"':s;};
  const plan=session.decision.plan, headings=[...(plan.dimensions||[]).map(key=>dimensions[key]),'数值'];
  const csv='\ufeff'+[headings,...session.rows].map(row=>row.map(escape).join(',')).join('\r\n');
  const url=URL.createObjectURL(new Blob([csv],{type:'text/csv;charset=utf-8'})),link=document.createElement('a');link.href=url;link.download='电商售后问数结果.csv';link.click();URL.revokeObjectURL(url);
});
(async()=>{updateDimensions();for(const option of $('dimension').options) option.selected=option.value==='day';
  try{const choices=await request('/choices');$('choice-metric').replaceChildren(...Object.entries(choices).map(([key,value])=>new Option(value,key)));const id=localStorage.getItem('ride.session');if(id){session=await request('/sessions/'+encodeURIComponent(id));render();}}
  catch{notice('暂时无法恢复会话。请确认后端已启动，或点击“新建会话”重新开始。');}
})();
