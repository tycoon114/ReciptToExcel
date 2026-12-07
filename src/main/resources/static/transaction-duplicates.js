"use strict";
window.TransactionDuplicates=(()=>{
  const labels={CARD_PDF:"법인카드",ACCOUNT_PDF:"계좌 입출금",TAX_INVOICE:"세금계산서"};
  const el=id=>document.getElementById(id);
  let documents=[],page=0,saving=false;
  const included=(doc,row)=>doc.duplicateReviews?.[row.annotationKey]?.included!==false;
  const pending=review=>["PENDING","LATER"].includes(review?.status);
  const member=(doc,row)=>doc.file.id+"/"+row.annotationKey;
  const currency=row=>row.currency || "통화 미확인";
  const money=(value,unit)=>value==null?"미기재":value.toLocaleString("ko-KR")+" "+unit;
  function totals(docs,month){
    const groups=new Map();
    for(const doc of docs)for(const row of doc.analysis.rows){
      if(month && !row.date.startsWith(month+"-"))continue;
      if(!pending(doc.duplicateReviews?.[row.annotationKey]))continue;
      const key=(labels[doc.file.kind] || doc.file.kind)+" · "+currency(row);
      if(!groups.has(key))groups.set(key,{count:0,amount:0,deposit:0,withdrawal:0,missing:0,account:doc.file.kind==="ACCOUNT_PDF"});
      const value=groups.get(key);value.count++;value.amount+=row.amount??0;value.deposit+=row.deposit??0;value.withdrawal+=row.withdrawal??0;
      if(row.amount==null && !value.account)value.missing++;
    }
    return groups;
  }
  function renderSummary(target,docs,month){
    const container=el(target);container.replaceChildren();
    const groups=totals(docs,month);
    if(!groups.size){container.textContent="중복 의심으로 집계 보류 중인 내역이 없습니다.";return;}
    for(const [label,value]of groups){
      const p=document.createElement("p");
      p.textContent=`${label}: 보류 ${value.count}건 · `+(value.account?
        `보류 입금 ${value.deposit.toLocaleString("ko-KR")} / 보류 출금 ${value.withdrawal.toLocaleString("ko-KR")}`:
        `보류 금액 ${value.amount.toLocaleString("ko-KR")}${value.missing?` · 금액 미기재 ${value.missing}건`:""}`);
      container.append(p);
    }
  }
  function goReview(){
    el("transaction-analysis-dialog").close();
    el("transaction-duplicate-kind").value="";
    el("transaction-duplicate-filter").value="pending";page=0;render();
    ImportHome.showView("imports");
    ImportHome.showTab("duplicates");
    el("transaction-duplicate-title").focus();
    el("transaction-duplicates").scrollIntoView({block:"start"});
  }
  function showAnalysisNotice(docs){
    const count=Array.from(totals(docs,"").values()).reduce((sum,value)=>sum+value.count,0);
    if(!count)return;
    documents=docs;render();
    el("transaction-analysis-count").textContent=`중복 의심으로 집계 보류 중인 새 후보 ${count}건 (등록 자료 전체 · 나중에 확인 포함)`;
    renderSummary("transaction-analysis-summary",docs,"");
    const dialog=el("transaction-analysis-dialog");
    if(!dialog.open)dialog.showModal();
    el("transaction-analysis-title").focus();
  }
  function source(item){
    const box=document.createElement("div"),row=item.row,doc=item.doc;
    const line=document.createElement("p");
    line.textContent=`${row.date} ${row.time || "시각 미기재"} · ${row.party || row.description || "거래처 미기재"} · `+
      (doc.file.kind==="ACCOUNT_PDF"?`입금 ${money(row.deposit,currency(row))} / 출금 ${money(row.withdrawal,currency(row))}`:money(row.amount,currency(row)));
    const details=document.createElement("p");details.className="results-note";
    details.textContent=`${doc.file.name} · ${row.sheet?row.sheet+" · ":row.page+"쪽 · "}${row.line}행 · ${row.type || "구분 미기재"} · 번호 ${row.reference || "미기재"} · 사업자번호 ${row.businessNumber || "미기재"}`;
    box.append(line,details);
    if(doc.file.mediaType!=="application/x-receipt-generated-test"){
      const link=document.createElement("a");link.textContent="원본 받기";link.className="text-button";
      link.href="/api/imports/"+encodeURIComponent(doc.file.id)+"/original";box.append(link);
    }
    return box;
  }
  async function decide(item,action){
    if(saving)return;saving=true;render();
    const status=el("transaction-duplicate-status");status.setAttribute("role","status");status.textContent="판단을 저장하고 집계를 갱신하고 있습니다…";
    try{
      documents=await api("/api/imports/transaction-duplicates",{method:"POST",headers:{"Content-Type":"application/json"},
        body:JSON.stringify({member:member(item.doc,item.row),representative:item.review.representative,action,expectedVersion:item.review.version})});
      window.dispatchEvent(new CustomEvent("transaction-duplicates-changed",{detail:documents}));
      status.textContent="저장했습니다. 월별 결과와 새로 만드는 엑셀에 반영됩니다.";
    }catch(error){status.textContent=error.message;status.setAttribute("role","alert");}
    finally{saving=false;render();}
  }
  function render(){
    if(!el("transaction-duplicate-items"))return;
    renderSummary("transaction-duplicate-summary",documents,"");
    const all=new Map(),items=[];
    for(const doc of documents)for(const row of doc.analysis.rows){
      const review=doc.duplicateReviews?.[row.annotationKey],item={doc,row,review};all.set(member(doc,row),item);
      if(review && review.status!=="PRIMARY")items.push(item);
    }
    const kind=el("transaction-duplicate-kind").value,filter=el("transaction-duplicate-filter").value;
    const selected=items.filter(item=>(!kind || item.doc.file.kind===kind) && (filter==="all" || pending(item.review)));
    page=Math.min(page,Math.max(0,Math.ceil(selected.length/20)-1));
    const body=el("transaction-duplicate-items");body.replaceChildren();
    for(const item of selected.slice(page*20,page*20+20)){
      const article=document.createElement("article");article.className="transaction-duplicate-item";
      const heading=document.createElement("h3");heading.textContent=(labels[item.doc.file.kind] || "")+" · "+item.review.label;
      article.append(heading);
      const columns=document.createElement("div");columns.className="transaction-duplicate-compare";
      const existing=all.get(item.review.representative);
      for(const [title,value]of [["기존 반영 거래",existing],["새 후보 거래",item]]){
        const section=document.createElement("section"),h=document.createElement("h4");
        h.textContent=title;section.append(h);
        if(value)section.append(source(value));columns.append(section);
      }
      const reason=document.createElement("p");reason.textContent=item.review.reason;
      const buttons=document.createElement("div");buttons.className="row";
      for(const [action,label]of [["SAME","같은 거래"],["SEPARATE","별개 거래"],["LATER","나중에 확인"]]){
        const button=document.createElement("button");button.type="button";button.className="button";button.textContent=label;
        button.disabled=saving;button.setAttribute("aria-pressed",String(item.review.status===action));
        button.addEventListener("click",()=>decide(item,action));buttons.append(button);
      }
      article.append(columns,reason,buttons);body.append(article);
    }
    el("transaction-duplicate-empty").hidden=selected.length>0;
    el("transaction-duplicate-page").textContent=`${selected.length}건 · ${page+1}/${Math.max(1,Math.ceil(selected.length/20))}쪽`;
    el("transaction-duplicate-previous").disabled=saving || page===0;
    el("transaction-duplicate-next").disabled=saving || (page+1)*20>=selected.length;
  }
  function init(){
    documents=window.ImportHome.getDocuments();
    for(const id of ["transaction-duplicate-kind","transaction-duplicate-filter"])el(id).addEventListener("change",()=>{page=0;render();});
    el("transaction-duplicate-previous").addEventListener("click",()=>{page--;render();});
    el("transaction-duplicate-next").addEventListener("click",()=>{page++;render();});
    el("results-duplicate-review").addEventListener("click",goReview);
    el("transaction-analysis-review").addEventListener("click",goReview);
    document.querySelectorAll("[data-close-transaction-analysis]").forEach(button=>
      button.addEventListener("click",()=>el("transaction-analysis-dialog").close()));
    el("transaction-analysis-dialog").addEventListener("click",event=>{
      if(event.target!==el("transaction-analysis-dialog"))return;
      const box=event.target.getBoundingClientRect();
      if(event.clientX<box.left || event.clientX>box.right || event.clientY<box.top || event.clientY>box.bottom)event.target.close();
    });
    render();
  }
  window.addEventListener("imports-analysis-changed",event=>{documents=event.detail;render();});
  document.addEventListener("DOMContentLoaded",init);
  return {included,pending,renderSummary,showAnalysisNotice};
})();
