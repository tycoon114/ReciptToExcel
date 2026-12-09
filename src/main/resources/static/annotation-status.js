"use strict";
window.AnnotationInputStatus=(()=>{
  const labels={EMPTY:"미입력",ENTERED:"입력됨",CONFIRMED:"사용자 확인 완료"};
  const complete=value=>!!value?.purpose?.trim()&&["업무용","개인용","혼합"].includes(value.businessRelation);
  const status=value=>!complete(value)?"EMPTY":value.confirmedAt?"CONFIRMED":"ENTERED";
  function renderMonthly(documents,month,blocked){
    const counts={EMPTY:0,ENTERED:0,CONFIRMED:0};let excluded=0;
    for(const doc of documents)if(doc.file.kind!=="RECEIPT_PHOTO")for(const row of doc.analysis.rows){
      if(!month||!row.date?.startsWith(month+"-"))continue;
      if(!TransactionDuplicates.included(doc,row)){excluded++;continue;}
      counts[status(doc.annotations?.[row.annotationKey])]++;
    }
    for(const button of document.querySelectorAll("[data-annotation-state]")){
      const state=button.dataset.annotationState;button.textContent=labels[state]+" "+counts[state]+"건";
      button.disabled=blocked||!counts[state];
    }
    document.getElementById("results-annotations-note").textContent="집계 포함 거래 기준 · 사용 목적 미선택 또는 업무 관련성 미확인은 미입력에 포함합니다. 확인 완료는 거래 설명의 확인이며 세무상 공제 확정과 별개입니다."+(excluded?" 중복 보류·제외 "+excluded+"건은 건수에서 제외했습니다.":"");
  }
  return {complete,status,labels,renderMonthly};
})();
