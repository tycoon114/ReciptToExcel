"use strict";
window.VatDuplicateReview=(()=>{
  const el=id=>document.getElementById(id),make=(tag,text,cls)=>{const n=document.createElement(tag);if(text!=null)n.textContent=text;if(cls)n.className=cls;return n;};
  const money=value=>value==null?"미확인":Number(value).toLocaleString("ko-KR")+"원";
  let documents=[],page=0,saving=false,revision=0;
  function entries(docs){
    const result=[];
    for(const doc of docs)for(const row of doc.analysis.rows){
      if(!TransactionDuplicates.included(doc,row))continue;
      const cross=doc.vatDuplicateReviews?.[row.annotationKey];
      if(cross)result.push({doc,row,cross});
    }
    return result;
  }
  function groups(){
    const grouped=new Map();
    for(const item of entries(documents)){
      if(!grouped.has(item.cross.groupId))grouped.set(item.cross.groupId,[]);
      grouped.get(item.cross.groupId).push(item);
    }
    return [...grouped.values()].sort((a,b)=>a[0].row.date.localeCompare(b[0].row.date)||a[0].cross.groupId.localeCompare(b[0].cross.groupId));
  }
  async function refresh(){
    const request=++revision,docs=await api("/api/imports/analysis");
    if(request!==revision)return;documents=docs;
    window.dispatchEvent(new CustomEvent("vat-duplicates-changed",{detail:docs}));
  }
  async function decide(group,action){
    if(saving)return;
    const current=group[0].cross;
    const label={SAME:"같은 거래",SEPARATE:"별개 거래",LATER:"나중에 확인"}[action];
    if(!window.confirm(label+"로 저장할까요?\n원본 거래와 사용액은 유지하고 부가세 공제 후보만 다시 계산합니다."))return;
    ++revision;saving=true;render();el("vat-duplicate-message").textContent="중복 공제 판단을 저장하고 있습니다…";
    try{
      documents=await api("/api/imports/vat-duplicates",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({groupId:current.groupId,action,expectedVersion:current.version})});
      window.dispatchEvent(new CustomEvent("vat-duplicates-changed",{detail:documents}));
      el("vat-duplicate-message").textContent="저장했습니다. 월별 결과를 갱신했으며 엑셀은 다시 만들어 주세요. 완료한 판단은 표시에서 ‘판단 완료 포함 전체’를 선택하면 변경할 수 있습니다.";
    }catch(error){
      el("vat-duplicate-message").textContent=error.message;
      try{await refresh();}catch(refreshError){el("vat-duplicate-message").textContent+=" / "+refreshError.message;}
    }finally{saving=false;render();}
  }
  function render(){
    const all=groups(),filtered=all.filter(group=>el("vat-duplicate-filter").value==="all"||group[0].cross.needsReview);
    const pages=Math.max(1,Math.ceil(filtered.length/10));page=Math.min(page,pages-1);
    const list=el("vat-duplicate-items");list.replaceChildren();
    const amounts=entries(documents);
    el("vat-duplicate-summary").textContent=`전체 ${all.length}건 / 검토 필요 ${all.filter(g=>g[0].cross.needsReview).length}건 / 중복 제외 세액 ${money(amounts.reduce((s,x)=>s+(x.cross.excludedVat??0),0))} / 중복 공제 보류 후보 ${money(amounts.reduce((s,x)=>s+(x.cross.heldVat??0),0))}. 불공제와 별도입니다.`;
    el("vat-duplicate-page").textContent=`${filtered.length}건 · ${page+1} / ${pages}페이지`;
    el("vat-duplicate-previous").disabled=saving||page===0;el("vat-duplicate-next").disabled=saving||page===pages-1;el("vat-duplicate-refresh").disabled=saving;
    for(const group of filtered.slice(page*10,(page+1)*10)){
      const cross=group[0].cross,article=make("article",null,"vat-duplicate-item");
      article.append(make("h3",group[0].row.date+" / "+group[0].row.party+" / "+cross.label),make("p",cross.reason));
      const scroll=make("div",null,"table-scroll"),table=make("table"),head=make("thead"),header=make("tr"),body=make("tbody");
      for(const label of ["자료 종류","거래일","거래처","사업자번호","합계금액","원본 부가세","조정 전 공제 후보","조정 후 공제 후보","중복 제외 세액","중복 공제 보류 후보","사용 목적","업무 관련성","원본 위치"])header.append(make("th",label));
      head.append(header);table.append(head,body);scroll.append(table);
      for(const item of group){
        const {doc,row,cross:review}=item,tr=make("tr"),annotation=doc.annotations?.[row.annotationKey];
        for(const text of [doc.file.kind==="CARD_PDF"?"법인카드":"매입 세금계산서",row.date,row.party,row.businessNumber||"미기재",money(row.amount),money(row.vat),money(review.baseVat),money(review.effectiveVat),money(review.excludedVat),money(review.heldVat),annotation?.purpose||"미입력",annotation?.businessRelation||"미입력",doc.file.name+" / "+(row.sheet||row.page+"쪽")+" / "+row.line+"행"])tr.append(make("td",text));
        body.append(tr);
      }
      article.append(scroll);
      const actions=make("div",null,"row");
      const positive=group.filter(x=>(x.row.amount??0)>0).length;
      for(const [action,label] of [["SAME","같은 거래"],["SEPARATE","별개 거래"],["LATER","나중에 확인"]]){
        const button=make("button",label,"button"+(cross.status===action?" primary":""));button.type="button";
        button.disabled=saving||(action==="SAME"&&positive!==2);button.addEventListener("click",()=>decide(group,action));actions.append(button);
      }
      article.append(actions);
      if(positive!==2)article.append(make("p","여러 카드·세금계산서가 겹친 후보입니다. 같은 거래로 일괄 확정하지 않습니다. ‘별개 거래’는 이 묶음의 모든 거래를 각각 반영합니다."));
      list.append(article);
    }
    if(!filtered.length)list.append(make("p","표시 조건에 해당하는 중복 공제 의심건이 없습니다. 분석한 카드·매입 세금계산서가 대상이며, 날짜가 다른 결제·월 합산·분할 결제는 별도 확인이 필요합니다."));
  }
  function renderMonthly(docs,month){
    let total=0,excluded=0,held=0;const pending=new Set();
    for(const doc of docs){
      const taxes=new Map((doc.analysis.cardReviews||[]).map(tax=>[tax.page+"/"+tax.line+"/"+(tax.sheet||""),tax]));
      for(const row of doc.analysis.rows){
        if(!month||!row.date.startsWith(month+"-")||row.currency!=="KRW"||!TransactionDuplicates.included(doc,row))continue;
        if(doc.file.kind!=="CARD_PDF"&&!(doc.file.kind==="TAX_INVOICE"&&row.type==="매입"))continue;
        const review=doc.vatDuplicateReviews?.[row.annotationKey];
        const value=doc.file.kind==="CARD_PDF"?CardCancellationReview.effective(doc,row,taxes.get(row.page+"/"+row.line+"/"+(row.sheet||""))):(review?review.effectiveVat:doc.invoiceReviews?.[row.annotationKey]?.candidateVat);
        total+=value??0;
        if(review){excluded+=review.excludedVat??0;held+=review.heldVat??0;if(review.needsReview)pending.add(review.groupId);}
      }
    }
    el("results-vat-combined").textContent=money(total);el("results-vat-duplicate-excluded").textContent=money(excluded);el("results-vat-duplicate-held").textContent=money(held);
    el("results-vat-duplicate-summary").textContent=`중복 공제 검토 필요 ${pending.size}건. 미확인 추가 공제는 보류합니다. 원본 두 행과 카드 사용액은 유지합니다. 날짜가 다른 결제·월 합산·분할 결제는 자동 대조 범위 밖이며 최종 환급액은 아닙니다.`;
  }
  function init(){
    el("vat-duplicate-filter").addEventListener("change",()=>{page=0;render();});
    el("vat-duplicate-previous").addEventListener("click",()=>{page=Math.max(0,page-1);render();});
    el("vat-duplicate-next").addEventListener("click",()=>{page++;render();});
    el("vat-duplicate-refresh").addEventListener("click",()=>refresh().catch(error=>{el("vat-duplicate-message").textContent=error.message;}));
    el("results-vat-duplicate-review").addEventListener("click",()=>{ImportHome.showView("imports");ImportHome.showTab("duplicates");el("vat-duplicate-title").scrollIntoView({block:"start"});});
    window.addEventListener("imports-analysis-changed",event=>{++revision;documents=event.detail;render();});
    documents=ImportHome.getDocuments();render();
  }
  init();return {renderMonthly};
})();
