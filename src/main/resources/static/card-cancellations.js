"use strict";
window.CardCancellationReview=(()=>{
  const el=id=>document.getElementById(id);
  let saving=false,lastDocuments=[],lastMonth="";
  const key=(doc,row)=>doc.file.id+"/"+row.annotationKey;
  const review=(doc,row)=>doc.cancellationReviews?.[row.annotationKey];
  const effective=(doc,row,tax)=>doc.vatDuplicateReviews?.[row.annotationKey]?doc.vatDuplicateReviews[row.annotationKey].effectiveVat:(review(doc,row)?review(doc,row).effectiveVat:(tax?.candidateVat??null));
  function base(row,tax){
    if((row.amount??0)<0 || /취소|환불/.test(row.type || ""))return 0;
    if(tax?.candidateVat!=null)return tax.candidateVat;
    return ["NON_DEDUCTIBLE","NO_VAT"].includes(tax?.review?.code)?0:null;
  }
  function needsReview(doc,row,tax){
    if(doc.vatDuplicateReviews?.[row.annotationKey]?.needsReview)return true;
    const item=review(doc,row);
    if(item?.needsReview)return true;
    if(item && ["FULL_LINKED","PARTIAL_LINKED","ORIGINAL_LINKED"].includes(item.status) && item.effectiveVat!=null)return false;
    return !tax || tax.review.code==="REVIEW";
  }
  const money=value=>value==null?"미확인":value.toLocaleString("ko-KR")+"원";
  function entries(documents){
    const values=[];
    for(const doc of documents)if(doc.file.kind==="CARD_PDF"){
      const taxes=new Map((doc.analysis.cardReviews || []).map(tax=>[tax.page+"/"+tax.line+"/"+(tax.sheet || ""),tax]));
      for(const row of doc.analysis.rows)values.push({doc,row,review:review(doc,row),tax:taxes.get(row.page+"/"+row.line+"/"+(row.sheet || ""))});
    }
    return values;
  }
  async function decide(item,original,action){
    if(saving)return;saving=true;render(lastDocuments,lastMonth);
    const status=el("results-cancellation-message");status.textContent="취소 연결을 저장하고 세액 소계를 갱신하고 있습니다…";
    try{
      const docs=await api("/api/imports/card-cancellations",{method:"POST",headers:{"Content-Type":"application/json"},
        body:JSON.stringify({member:key(item.doc,item.row),original,action,expectedVersion:item.review.version})});
      lastDocuments=docs;
      window.dispatchEvent(new CustomEvent("card-cancellations-changed",{detail:docs}));
      status.textContent="저장했습니다. 변경된 엑셀은 새로 내려받아 주세요.";
    }catch(error){status.textContent=error.message;}
    finally{saving=false;render(lastDocuments,lastMonth);}
  }
  function render(documents,month){
    lastDocuments=documents;lastMonth=month;
    const all=entries(documents),index=new Map(all.map(item=>[key(item.doc,item.row),item]));
    const selected=all.filter(item=>month && item.row.date.startsWith(month+"-") && TransactionDuplicates.included(item.doc,item.row));
    const krw=selected.filter(item=>item.row.currency==="KRW");
    const before=krw.reduce((sum,item)=>sum+(item.review?item.review.baseVat??0:base(item.row,item.tax)??0),0);
    const adjustment=krw.reduce((sum,item)=>sum+(item.review?.adjustmentVat??0),0);
    const held=krw.reduce((sum,item)=>sum+(item.review?.heldVat??0),0);
    el("results-vat-before-cancellation").textContent=money(before);
    el("results-vat-cancellation-adjustment").textContent=money(adjustment);
    el("results-vat-cancellation-held").textContent=money(held);
    const cancels=selected.filter(item=>item.review?.role==="CANCELLATION");
    const pendingKeys=new Set();
    for(const item of selected)if(item.review?.needsReview){
      if(item.review.role==="CANCELLATION")pendingKeys.add(key(item.doc,item.row));else for(const id of item.review.candidates)pendingKeys.add(id);
    }
    const pending=pendingKeys.size;
    el("results-cancellation-summary").textContent=`취소·환불 ${cancels.length}건 / 전액 취소 세액 조정 ${cancels.filter(item=>item.review.status==="FULL_LINKED").length}건 / 부분 취소 세액 조정 ${cancels.filter(item=>item.review.status==="PARTIAL_LINKED").length}건 / 검토 필요 ${pending}건. `+
      (pending?"미연결·세액 미확정·복수 취소 또는 다른 월 거래가 있어 세무사 검토가 필요한 잠정 소계입니다.":"사용액은 원본 음수 금액으로 한 번만 차감합니다. 공제 후보 소계는 환급 확정액이 아닙니다.");
    const body=el("results-cancellation-rows");body.replaceChildren();
    for(const item of cancels.slice(0,200)){
      const tr=document.createElement("tr"),row=item.row,info=item.review,original=index.get(info.original);
      for(const value of [row.date,row.party,money(row.amount)+" / "+(row.currency || "통화 미확인"),info.label,
        original?`${original.row.date} / ${money(original.row.amount)} / ${original.doc.file.name}`:"연결 미확정",
        money(info.adjustmentVat),money(original?.review?.baseVat!=null&&info.adjustmentVat!=null?original.review.baseVat+info.adjustmentVat:null),info.reason,item.doc.file.name+" / "+(row.sheet || row.page+"쪽")+" / "+row.line+"행"]){
        const td=document.createElement("td");td.textContent=value;tr.append(td);
      }
      const actions=document.createElement("td"),select=document.createElement("select");
      select.setAttribute("aria-label",row.date+" "+row.party+" 취소 원거래");
      const empty=document.createElement("option");empty.value="";empty.textContent="전액·부분 취소 원거래 선택";select.append(empty);
      for(const id of info.candidates){
        const candidate=index.get(id);
        if(!candidate || candidate.row.amount < -row.amount)continue;
        const option=document.createElement("option");option.value=id;
        option.textContent=`${candidate.row.date} ${candidate.row.time || ""} / ${money(candidate.row.amount)} / 승인 ${candidate.row.reference || "미기재"} / ${candidate.doc.file.name}`;
        select.append(option);
      }
      select.value=info.original || "";select.disabled=saving || select.options.length===1;actions.append(select);
      const link=document.createElement("button");link.type="button";link.className="button";link.textContent="연결 확인";
      link.disabled=saving || !select.value;select.addEventListener("change",()=>{link.disabled=saving || !select.value;});
      link.addEventListener("click",()=>decide(item,select.value,"LINK"));actions.append(link);
      if(info.original){
        const unlink=document.createElement("button");unlink.type="button";unlink.className="button";unlink.textContent="연결 해제";unlink.disabled=saving;
        unlink.addEventListener("click",()=>decide(item,"","REVIEW"));actions.append(unlink);
      }
      tr.append(actions);body.append(tr);
    }
    el("results-cancellation-empty").hidden=cancels.length>0 && cancels.length<=200;
    el("results-cancellation-empty").textContent=cancels.length>200?`${cancels.length}건 중 200건 표시. 전체는 엑셀에서 확인하세요.`:(pending?"선택한 월의 원거래에 다른 월의 취소가 연결되어 있습니다. 거래별 부가세 표의 연결 사유도 확인해 주세요.":"선택한 월의 취소·환불 내역이 없습니다.");
  }
  return {render,review,effective,base,needsReview};
})();
