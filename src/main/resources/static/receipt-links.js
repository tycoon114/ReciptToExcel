"use strict";
window.ReceiptLinks=(()=>{
  const el=id=>document.getElementById(id),labels={AUTO:"자동 연결",MANUAL:"직접 연결",PENDING:"읽기 대기",UNLINKED:"연결 해제",UNMATCHED:"미연결",REVIEW:"확인 필요",STALE:"연결 재확인"};
  let view={receipts:[],cards:[],version:""},busy=false,revision=0,externalBusy=false;
  let pageIndex=0,scope="month";
  const pageSize=10,drafts=new Map();
  const localMonth=()=>{const d=new Date();return d.getFullYear()+"-"+String(d.getMonth()+1).padStart(2,"0");};
  function receiptMonth(link,cards){
    const date=(link.member?cards.get(link.member)?.date:link.receipt.date)||"";
    return /^\d{4}-(0[1-9]|1[0-2])-\d{2}$/.test(date)?date.slice(0,7):"";
  }
  const money=value=>value==null?"금액 미확인":Number(value).toLocaleString("ko-KR")+"원";
  const make=(tag,text,cls)=>{const n=document.createElement(tag);if(text!=null)n.textContent=text;if(cls)n.className=cls;return n;};
  const cardLabel=c=>[c.date||"날짜 미확인",c.time,c.party,money(c.amount),c.currency,c.approval?"승인 "+c.approval:"",c.file,c.location].filter(Boolean).join(" / ");
  function message(text,error=false){el("receipt-link-status").textContent=text;el("receipt-link-status").classList.toggle("error",error);}
  function render(){
    const body=el("receipt-link-items");body.replaceChildren();
    el("receipt-link-read").disabled=busy||externalBusy||!view.receipts.length;
    el("receipt-link-refresh").disabled=busy||externalBusy;
    const linked=view.receipts.filter(x=>x.member).length;
    window.dispatchEvent(new Event("receipt-links-updated"));
    el("receipt-link-summary").textContent=`영수증 ${view.receipts.length}장 / 연결 ${linked}장 / 미연결·확인 대기 ${view.receipts.length-linked}장. 사진이 없어도 카드 금액과 부가세 계산은 유지됩니다.`;
    const filter=el("receipt-link-filter").value,query=el("receipt-link-search").value.trim().toLocaleLowerCase();
    const allCards=view.cards.filter(c=>!query||cardLabel(c).toLocaleLowerCase().includes(query));
    const cards=new Map(view.cards.map(card=>[card.member,card]));
    const selectedMonth=el("receipt-link-month").value;
    const unknown=link=>link.status==="PENDING"||!receiptMonth(link,cards);
    const unknownCount=view.receipts.filter(unknown).length;
    el("receipt-link-scope-unknown").textContent="날짜 미확인·읽기 대기 ("+unknownCount+"장)";
    el("receipt-link-scope-month").setAttribute("aria-pressed",String(scope==="month"));
    el("receipt-link-scope-unknown").setAttribute("aria-pressed",String(scope==="unknown"));
    const filtered=view.receipts.filter(link=>(scope==="unknown"?unknown(link):!unknown(link)&&receiptMonth(link,cards)===selectedMonth)&&(filter!=="pending"||!link.member));
    const pages=Math.max(1,Math.ceil(filtered.length/pageSize));pageIndex=Math.min(pageIndex,pages-1);
    el("receipt-link-page").textContent=(scope==="unknown"?"날짜 미확인·읽기 대기":selectedMonth)+" · "+filtered.length+"장 · "+(pageIndex+1)+" / "+pages+"페이지 (10장씩)";
    el("receipt-link-previous").disabled=pageIndex===0;
    el("receipt-link-next").disabled=pageIndex>=pages-1;
    const validKeys=new Set(view.receipts.map(link=>link.receipt.key));
    for(const key of drafts.keys())if(!validKeys.has(key))drafts.delete(key);
    let shown=0;
    for(const link of filtered.slice(pageIndex*pageSize,(pageIndex+1)*pageSize)){
      shown++;
      const page=link.receipt,article=make("article",null,"receipt-link-item"),preview=make("a");
      preview.href=`/api/imports/receipt-links/${encodeURIComponent(page.fileId)}/${page.page}/image`;preview.target="_blank";preview.rel="noopener";
      const img=make("img");img.loading="lazy";img.src=preview.href;img.alt=page.name+" "+page.page+"쪽 영수증";preview.append(img);
      const content=make("div");content.append(make("h3",page.name+" / "+page.page+"쪽"),make("strong",labels[link.status]||link.status),
        make("p",[page.date||"날짜 미확인",page.time,page.party,money(page.amount),page.approval?"승인 "+page.approval:"승인번호 미확인"].filter(Boolean).join(" / ")),make("p",link.reason));
      const current=view.cards.find(c=>c.member===link.member);
      if(current)content.append(make("p","연결된 카드: "+cardLabel(current),"receipt-linked-card"));
      const select=make("select");select.setAttribute("aria-label",page.name+" "+page.page+"쪽 연결할 카드 거래");
      const empty=make("option","연결할 카드 거래를 선택하세요");empty.value="";select.append(empty);
      const candidateSet=new Set(link.candidates),choices=allCards.filter(c=>candidateSet.has(c.member)).slice(0,100);
      for(const card of allCards){if(choices.length>=100)break;if(!candidateSet.has(card.member))choices.push(card);}
      if(current&&!choices.some(c=>c.member===current.member))choices.unshift(current);
      choices.sort((a,b)=>Number(candidateSet.has(b.member))-Number(candidateSet.has(a.member)));
      for(const card of choices){const option=make("option",(candidateSet.has(card.member)?"날짜·금액 후보 / ":"")+cardLabel(card));option.value=card.member;select.append(option);}
      const draft=view.cards.find(c=>c.member===drafts.get(page.key));
      if(draft&&!choices.some(c=>c.member===draft.member)){
        const option=make("option",cardLabel(draft));option.value=draft.member;select.append(option);
      }
      select.value=draft?.member||link.member||"";select.disabled=busy||externalBusy;
      select.addEventListener("change",()=>drafts.set(page.key,select.value));content.append(select);
      if(allCards.length>100)content.append(make("p","카드 선택은 후보 우선 최대 100건을 표시합니다. 위 카드 검색으로 날짜·거래처·금액을 좁혀 주세요."));
      const actions=make("div",null,"receipt-link-actions");
      const save=make("button","연결 확인·변경","button primary");save.type="button";save.disabled=busy||externalBusy;
      save.addEventListener("click",()=>{
        const card=view.cards.find(c=>c.member===select.value);if(!card){message("연결할 카드 거래를 선택해 주세요.",true);return;}
        const same=link.candidates.includes(card.member);
        if(!window.confirm(`${page.name} ${page.page}쪽\n\n${cardLabel(card)}\n\n${same?"날짜·금액이 같은 후보입니다. 사진을 확인하고 연결할까요?":"날짜·금액이 일치하지 않거나 OCR로 확인하지 못한 거래입니다. 원본을 직접 확인한 거래에 연결할까요?"}`))return;
        change(link,"LINK",card.member).catch(error=>message(error.message,true));
      });actions.append(save);
      for(const [action,label]of [["NONE","연결 해제"],["AUTO","자동 연결 재검토"]]){
        const button=make("button",label,"button");button.type="button";button.disabled=busy||externalBusy;
        button.addEventListener("click",()=>change(link,action,"").catch(error=>message(error.message,true)));actions.append(button);
      }
      const reread=make("button","이 파일 다시 읽기","button");reread.type="button";reread.disabled=busy||externalBusy;
      reread.addEventListener("click",()=>read([page.fileId]).catch(error=>message(error.message,true)));actions.append(reread);content.append(actions);
      const details=make("details"),summary=make("summary","인식 원문·안내 보기"),pre=make("pre",page.text||"인식 원문이 없습니다.");
      details.append(summary,make("p",page.message),pre);content.append(details);article.append(preview,content);body.append(article);
    }
    if(!shown)body.append(make("p",view.receipts.length?"표시 조건에 해당하는 영수증이 없습니다.":"위에서 영수증 JPG·PNG 또는 PDF를 등록하세요. PDF는 한 페이지에 영수증 한 장을 넣어 주세요."));
  }
  async function refresh(){
    const request=++revision,result=await api("/api/imports/receipt-links");
    if(request!==revision)return;view=result;render();
  }
  async function change(link,action,member){
    if(busy||externalBusy)return;busy=true;window.dispatchEvent(new CustomEvent("receipt-links-busy",{detail:true}));render();
    try{++revision;view=await api("/api/imports/receipt-links",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({receipt:link.receipt.key,member,action,expectedVersion:view.version})});
      drafts.delete(link.receipt.key);
      message("연결 정보를 저장했습니다. 내려받은 엑셀은 다시 만들어 주세요.");
    }catch(error){await refresh();throw error;}finally{busy=false;window.dispatchEvent(new CustomEvent("receipt-links-busy",{detail:false}));render();}
  }
  async function read(ids){
    if(busy)return;busy=true;window.dispatchEvent(new CustomEvent("receipt-links-busy",{detail:true}));render();const failures=[];
    try{for(let i=0;i<ids.length;i++){
      const id=ids[i],page=view.receipts.find(x=>x.receipt.fileId===id)?.receipt;
      message(`${i+1}/${ids.length} ${page?.name||"영수증"} 읽는 중… PDF는 페이지별로 처리합니다.`);
      try{++revision;view=await api("/api/imports/receipt-links/"+encodeURIComponent(id)+"/analyze",{method:"POST"});render();}
      catch(error){failures.push((page?.name||id)+": "+error.message);}
    }
      message("영수증 읽기·연결을 마쳤습니다. 자동 연결과 확인 필요 항목을 원본과 대조하세요."+(failures.length?"\n"+failures.join("\n"):""),failures.length>0);
    }finally{busy=false;window.dispatchEvent(new CustomEvent("receipt-links-busy",{detail:false}));render();}
  }
  async function analyzePending(){
    await refresh();
    const ids=[...new Set(view.receipts.filter(x=>x.status==="PENDING").map(x=>x.receipt.fileId))];
    if(ids.length)await read(ids);
    else message("읽기 대기 중인 영수증이 없습니다. 필요하면 해당 파일의 다시 읽기를 눌러 주세요.");
  }
  function init(){
    el("receipt-link-month").value=localMonth();
    const reset=()=>{pageIndex=0;render();};
    const setMonth=value=>{el("receipt-link-month").value=value;scope="month";reset();};
    el("receipt-link-month").addEventListener("change",()=>{
      if(!el("receipt-link-month").validity.valid){el("receipt-link-month").value=localMonth();}
      scope="month";reset();
    });
    for(const [suffix,delta]of [["previous",-1],["next",1]])el("receipt-link-month-"+suffix).addEventListener("click",()=>{
      const [year,month]=el("receipt-link-month").value.split("-").map(Number);
      const serial=year*12+month-1+delta;
      if(serial<1900*12||serial>9999*12+11)return;
      setMonth(Math.floor(serial/12)+"-"+String(serial%12+1).padStart(2,"0"));
    });
    el("receipt-link-month-current").addEventListener("click",()=>setMonth(localMonth()));
    for(const value of ["month","unknown"])el("receipt-link-scope-"+value).addEventListener("click",()=>{scope=value;reset();});
    el("receipt-link-previous").addEventListener("click",()=>{pageIndex=Math.max(0,pageIndex-1);render();});
    el("receipt-link-next").addEventListener("click",()=>{pageIndex++;render();});
    el("receipt-link-read").addEventListener("click",()=>analyzePending().catch(error=>message(error.message,true)));
    el("receipt-link-refresh").addEventListener("click",()=>refresh().catch(error=>message(error.message,true)));
    el("receipt-link-filter").addEventListener("change",reset);el("receipt-link-search").addEventListener("input",render);
    for(const event of ["imports-changed","transaction-duplicates-changed","file-currency-changed"])
      window.addEventListener(event,()=>{if(!busy)refresh().catch(error=>message(error.message,true));});
    window.addEventListener("imports-busy",event=>{externalBusy=event.detail;render();});
    refresh().catch(error=>message(error.message,true));
  }
  function fileStatus(id){
    const pages=view.receipts.filter(x=>x.receipt.fileId===id);if(!pages.length)return "사진·PDF 읽기 대기";
    return `${pages.filter(x=>x.receipt.readAt).length}/${pages.length}쪽 읽음 / 연결 ${pages.filter(x=>x.member).length}장`;
  }
  init();return {analyzePending,refresh,fileStatus};
})();
