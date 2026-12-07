"use strict";
window.InvoiceVatReview=(()=>{
  const el=id=>document.getElementById(id),money=n=>n==null?"미확인":n.toLocaleString("ko-KR")+"원";
  function render(documents,month){
    const items=[];
    for(const doc of documents)if(doc.file.kind==="TAX_INVOICE")for(const row of doc.analysis.rows)
      if(month&&row.date.startsWith(month+"-"))items.push({doc,row,review:doc.invoiceReviews?.[row.annotationKey],annotation:doc.annotations?.[row.annotationKey],included:TransactionDuplicates.included(doc,row)});
    const purchases=items.filter(x=>x.included&&x.row.type==="매입"),krw=purchases.filter(x=>x.row.currency==="KRW");
    const total=krw.reduce((sum,x)=>sum+(x.row.vat??0),0),candidate=krw.reduce((sum,x)=>sum+(x.doc.vatDuplicateReviews?.[x.row.annotationKey]?x.doc.vatDuplicateReviews[x.row.annotationKey].effectiveVat??0:x.review?.candidateVat??0),0);
    el("results-invoice-vat-total").textContent=money(total);
    el("results-invoice-vat-candidate").textContent=money(candidate);
    el("results-invoice-vat-excluded").textContent=money(krw.filter(x=>x.review?.code==="NON_DEDUCTIBLE").reduce((sum,x)=>sum+(x.row.vat??0),0));
    const pending=items.filter(x=>x.included&&x.row.type!=="매출"&&(!x.review||x.review.code==="REVIEW"||x.doc.vatDuplicateReviews?.[x.row.annotationKey]?.needsReview));
    el("results-invoice-vat-pending").textContent=pending.length+"건";
    const unknown=items.filter(x=>x.included&&!["매입","매출"].includes(x.row.type)).length;
    el("results-invoice-vat-summary").textContent=`매입 ${purchases.length}건 / 매출 ${items.filter(x=>x.included&&x.row.type==="매출").length}건(공제 대상 제외) / 구분 미확인 ${unknown}건 / 세액 미기재 ${purchases.filter(x=>x.row.vat==null).length}건. 카드 소계와 따로 표시하며 카드·세금계산서 간 중복 공제는 아직 대조하지 않았습니다.`;
    const body=el("results-invoice-vat-rows");body.replaceChildren();
    items.sort((a,b)=>a.row.date.localeCompare(b.row.date));
    for(const item of items.slice(0,200)){
      const {row,review,annotation,doc}=item,tr=document.createElement("tr");
      const cross=doc.vatDuplicateReviews?.[row.annotationKey];
      const values=[row.date,row.type||"미지정",row.party,money(row.vat),item.included?money(cross?cross.effectiveVat:review?.candidateVat):"집계 제외",
        cross?.label||review?.label||"검토 필요",cross?.reason||review?.reason||"프로그램을 재시작하고 새로고침해 주세요.",annotation?.purpose||"미입력",annotation?.businessRelation||"미입력",
        annotation?.description??row.description??"",annotation?.memo||"",doc.duplicateReviews?.[row.annotationKey]?.label||"집계 포함",doc.file.name+" / "+(row.sheet||row.page+"쪽")+" / "+row.line+"행"];
      for(const value of values){const td=document.createElement("td");td.textContent=value;tr.append(td);}body.append(tr);
    }
    el("results-invoice-vat-empty").hidden=items.length>0&&items.length<=200;
    el("results-invoice-vat-empty").textContent=items.length>200?`${items.length}건 중 200건 표시. 전체는 엑셀에서 확인하세요.`:"선택한 월의 세금계산서 내역이 없습니다.";
  }
  return {render};
})();
