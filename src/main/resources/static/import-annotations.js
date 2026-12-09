"use strict";
window.ImportAnnotationsEditor=(()=>{
  const el=id=>document.getElementById(id);
  const purposes=["","직원 식사","거래처 식사·접대","사무용품","통신비","임차료","차량 관련","회의","출장·교통","기타"];
  const relations=["미확인","업무용","개인용","혼합"];
  const labels={CARD_PDF:"법인카드",ACCOUNT_PDF:"계좌 입출금",TAX_INVOICE:"세금계산서"};
  let rows=[],drafts=new Map(),month="",page=0,saving=false;
  const pageSize=50,selectedKeys=new Set();
  const key=item=>item.file.id+"/"+item.row.annotationKey;
  function sourceRows(documents){
    return documents.filter(source=>labels[source.file.kind]).flatMap(source=>{
      const taxes=new Map((source.analysis.cardReviews || []).map(tax=>[tax.page+"/"+tax.line+"/"+(tax.sheet || ""),tax]));
      return source.analysis.rows.filter(row=>row.date.startsWith(month+"-")).map(row=>({file:source.file,row,
        cross:source.vatDuplicateReviews?.[row.annotationKey],invoiceTax:source.invoiceReviews?.[row.annotationKey],value:source.annotations?.[row.annotationKey],duplicate:source.duplicateReviews?.[row.annotationKey],cancellation:source.cancellationReviews?.[row.annotationKey],tax:taxes.get(row.page+"/"+row.line+"/"+(row.sheet || ""))}));
    }).sort((a,b)=>a.row.date.localeCompare(b.row.date)||a.file.name.localeCompare(b.file.name));
  }
  function originalValues(item){return {purpose:item.value?.purpose || "",businessRelation:item.value?.businessRelation || "미확인",memo:item.value?.memo || "",description:item.value?.description ?? item.row.description ?? ""};}
  function values(item){return drafts.get(key(item)) || originalValues(item);}
  const fields=["purpose","businessRelation","memo","description"];
  function sameContent(a,b){return fields.every(name=>a[name]===b[name]);}
  function draftStatus(item){
    const current=values(item),action=current.confirmationAction||"KEEP";
    return AnnotationInputStatus.status({...current,confirmedAt:action==="CONFIRM"?"pending":action==="UNCONFIRM"||!sameContent(current,originalValues(item))?"":item.value?.confirmedAt});
  }
  function invalidate(item,current){
    if(!sameContent(current,values(item))&&(item.value?.confirmedAt||current.confirmationAction==="CONFIRM"))current.confirmationAction="UNCONFIRM";
    return current;
  }
  function remember(item,current,target=drafts){
    const original=originalValues(item);
    const action=current.confirmationAction||"KEEP";
    if(sameContent(current,original)&&action!=="CONFIRM"&&(action!=="UNCONFIRM"||!item.value?.confirmedAt))target.delete(key(item));
    else target.set(key(item),current);
  }
  function message(text,error=false){
    const box=el("annotations-message");box.textContent=text;box.hidden=false;box.classList.toggle("error",error);
  }
  function applyBulk(){
    if(saving)return;
    const purpose=el("annotations-bulk-purpose").value,relation=el("annotations-bulk-relation").value;
    const targets=rows.filter(item=>selectedKeys.has(key(item)));
    if(!targets.length||!purpose&&!relation)return;
    const next=new Map(drafts);
    for(const item of targets){
      const current={...values(item)};
      if(purpose)current.purpose=purpose;
      if(relation)current.businessRelation=relation;
      remember(item,invalidate(item,current),next);
    }
    if(next.size>1000){message("미저장 변경은 한 번에 1,000건까지 저장할 수 있습니다. 기존 변경을 먼저 저장하거나 선택 건수를 줄여 주세요.",true);return;}
    const changedCount=targets.filter(item=>JSON.stringify(values(item))!==JSON.stringify(next.get(key(item))||originalValues(item))).length;
    drafts=next;render();
    message(changedCount?"선택한 거래 중 "+changedCount+"건에 일괄 입력했습니다. 내용을 확인한 뒤 ‘저장·재검토’를 눌러 주세요.":"선택한 거래가 이미 같은 값입니다. 기존 미저장 변경이 있다면 ‘저장·재검토’를 눌러 주세요.");
  }
  function changed(item,name,value){
    remember(item,invalidate(item,{...values(item),[name]:value}));
    updateActions();
  }
  function applyConfirmation(action){
    if(saving)return;
    const targets=rows.filter(item=>selectedKeys.has(key(item)));if(!targets.length)return;
    const incomplete=targets.filter(item=>!AnnotationInputStatus.complete(values(item)));
    if(action==="CONFIRM"&&incomplete.length){message("선택"+" 거래 중 "+incomplete.length+"건은 사용 목적 또는 업무 관련성이 미입력입니다. 먼저 입력해 주세요.",true);return;}
    const next=new Map(drafts);
    for(const item of targets)remember(item,{...values(item),confirmationAction:action},next);
    if(next.size>1000){message("한 번에 1,000건까지 저장할 수 있습니다. 먼저 저장하거나 선택 건수를 줄여 주세요.",true);return;}
    drafts=next;render();message("선택 거래의 확인 상태를 변경했습니다. ‘저장·재검토’를 눌러야 반영됩니다.");
  }
  function updateActions(){
    el("annotations-save").disabled=saving || drafts.size===0;
    el("annotations-save").textContent=saving?"저장·재검토 중…":"저장·재검토";
    el("annotations-dirty").textContent=`미저장 ${drafts.size}건`;
    el("annotations-close").disabled=saving;
    el("annotations-kind").disabled=saving;
    for(const id of ["annotations-state","annotations-include-excluded"])el(id).disabled=saving;
    for(const id of ["annotations-confirm","annotations-unconfirm"])el(id).disabled=saving||!selectedKeys.size;
    const rowIndex=new Map(rows.map(item=>[key(item),item]));
    for(const node of el("annotations-rows").querySelectorAll("[data-annotation-status]")){
      const item=rowIndex.get(node.dataset.annotationStatus);if(!item)continue;
      const state=draftStatus(item),pending=values(item).confirmationAction;
      node.className="annotation-status annotation-status-"+state.toLowerCase();
      node.textContent=AnnotationInputStatus.labels[state]+(pending==="CONFIRM"?" · 저장 전":item.value?.confirmedAt&&state!=="CONFIRMED"?" · 재확인 필요":"");
    }
    el("annotations-previous").disabled=saving || page===0;
    const count=filteredRows().length;
    el("annotations-next").disabled=saving || (page+1)*pageSize>=count;
    const visible=filteredRows().slice(page*pageSize,(page+1)*pageSize),selected=visible.filter(item=>selectedKeys.has(key(item))).length;
    const all=el("annotations-select-page");all.checked=visible.length>0&&selected===visible.length;all.indeterminate=selected>0&&selected<visible.length;all.disabled=saving||!visible.length;
    el("annotations-selected").textContent="선택 "+selectedKeys.size+"건 · 현재 페이지 "+selected+"건";
    el("annotations-clear-selection").disabled=saving||!selectedKeys.size;
    el("annotations-bulk-purpose").disabled=saving;el("annotations-bulk-relation").disabled=saving;
    el("annotations-bulk-apply").disabled=saving||!selectedKeys.size||!el("annotations-bulk-purpose").value&&!el("annotations-bulk-relation").value;
    for(const checkbox of el("annotations-rows").querySelectorAll("input[data-annotation-selection]")){
      checkbox.checked=selectedKeys.has(checkbox.dataset.annotationSelection);checkbox.disabled=saving;
      checkbox.closest("tr").classList.toggle("annotation-selected",checkbox.checked);
    }
  }
  function filteredRows(){
    const kind=el("annotations-kind").value,state=el("annotations-state").value,excluded=el("annotations-include-excluded").checked;
    return rows.filter(item=>(!kind||item.file.kind===kind)&&(!state||draftStatus(item)===state)&&(excluded||item.duplicate?.included!==false));
  }
  function textCell(tr,text){const td=document.createElement("td");td.textContent=text;tr.append(td);return td;}
  function selectCell(tr,item,name,options){
    const td=document.createElement("td"),select=document.createElement("select");
    select.setAttribute("aria-label",`${item.row.date} ${item.row.party} ${name==="purpose"?"사용 목적":"업무 관련성"}`);
    for(const value of options){const option=document.createElement("option");option.value=value;option.textContent=value || "선택해 주세요";select.append(option);}
    select.value=values(item)[name];select.disabled=saving;
    select.addEventListener("change",()=>changed(item,name,select.value));td.append(select);tr.append(td);
  }
  function render(){
    const selected=filteredRows(),pages=Math.max(1,Math.ceil(selected.length/pageSize));page=Math.min(page,pages-1);
    const allowed=new Set(selected.map(key));for(const selectedKey of selectedKeys)if(!allowed.has(selectedKey))selectedKeys.delete(selectedKey);
    const body=el("annotations-rows");body.replaceChildren();
    const money=value=>value==null?"미기재":value.toLocaleString("ko-KR");
    for(const item of selected.slice(page*pageSize,(page+1)*pageSize)){
      const tr=document.createElement("tr"),row=item.row;
      const choiceCell=document.createElement("td"),choice=document.createElement("input");
      choice.type="checkbox";choice.dataset.annotationSelection=key(item);choice.checked=selectedKeys.has(key(item));choice.disabled=saving;
      choice.setAttribute("aria-label",row.date+" "+row.party+" "+labels[item.file.kind]+" "+item.file.name+" "+row.line+"행 선택");
      choice.addEventListener("change",()=>{if(choice.checked)selectedKeys.add(key(item));else selectedKeys.delete(key(item));updateActions();});
      choiceCell.className="annotations-select";choiceCell.append(choice);tr.append(choiceCell);
      textCell(tr,row.date);textCell(tr,labels[item.file.kind]);textCell(tr,row.party);
      const original=item.file.kind==="ACCOUNT_PDF"?`입금 ${money(row.deposit)} / 출금 ${money(row.withdrawal)}`:
        `합계 ${money(row.amount)} / 공급가액 ${money(row.supply)} / 부가세 ${money(row.vat)}`;
      textCell(tr,original+" · "+(row.currency || "통화 미확인")+(row.amountCompletion?.code==="COMPLETED"?
        " / 차액 보완: 공급가액 "+money(row.amountCompletion.supply)+" · 부가세 "+money(row.amountCompletion.vat):row.amountCompletion?.code==="BLOCKED"?" / 차액 보완 보류":""));
      const descriptionCell=document.createElement("td"),description=document.createElement("textarea"),source=document.createElement("small");
      description.rows=2;description.maxLength=2000;description.value=values(item).description;description.disabled=saving;
      description.setAttribute("aria-label",`${row.date} ${row.party} 적요`);description.placeholder="사용 내용을 적어 주세요";
      description.addEventListener("input",()=>changed(item,"description",description.value));
      source.textContent="원본: "+(row.description || "적요 없음");descriptionCell.append(description,source);tr.append(descriptionCell);
      const stateCell=document.createElement("td"),state=document.createElement("span");state.dataset.annotationStatus=key(item);stateCell.append(state);
      if(item.value?.confirmedAt){const time=document.createElement("small");time.textContent="저장된 확인: "+new Date(item.value.confirmedAt).toLocaleString("ko-KR");stateCell.append(time);}
      tr.append(stateCell);
      selectCell(tr,item,"purpose",purposes);selectCell(tr,item,"businessRelation",relations);
      const td=document.createElement("td"),memo=document.createElement("textarea");memo.rows=2;memo.maxLength=2000;memo.value=values(item).memo;memo.disabled=saving;
      memo.setAttribute("aria-label",`${row.date} ${row.party} 메모`);memo.addEventListener("input",()=>changed(item,"memo",memo.value));td.append(memo);tr.append(td);
      const review=item.invoiceTax?`${item.invoiceTax.label} · ${item.invoiceTax.reason}`:item.tax?`${item.tax.review.label} · ${item.tax.displayReason || item.tax.review.reason}`:
        item.file.kind==="CARD_PDF"?"보완 후 재검토 · 과세유형 미조회 시 국세청 조회가 추가로 필요합니다.":
        item.file.kind==="TAX_INVOICE"?"사용 목적·업무 관련성을 저장하면 매입 부가세를 재검토합니다.":"보완 정보 저장 · 계좌 금액에서 부가세를 추가로 계산하지 않습니다.";
      textCell(tr,(item.cross?item.cross.label+' · ':'')+(item.duplicate?item.duplicate.label+" · ":"")+(item.cancellation?item.cancellation.label+" · ":"")+review);textCell(tr,item.file.name+" · "+(row.sheet || row.page+"쪽")+" · "+row.line+"행");body.append(tr);
    }
    el("annotations-page").textContent=`${selected.length}건 · ${page+1}/${pages}페이지`;
    updateActions();
  }
  function close(){
    if(saving)return;
    if(drafts.size && !window.confirm("저장하지 않은 보완 정보가 있습니다. 저장하지 않고 닫을까요?"))return;
    drafts.clear();selectedKeys.clear();el("annotations-dialog").close();
  }
  function open(options={}){
    const monthInput=el("results-month");if(!monthInput.validity.valid || !monthInput.value)return;
    month=monthInput.value;drafts.clear();selectedKeys.clear();page=0;el("annotations-kind").value="";
    el("annotations-state").value=options.status||"";el("annotations-include-excluded").checked=options.includeExcluded!==false;
    el("annotations-bulk-purpose").value="";el("annotations-bulk-relation").value="";
    rows=sourceRows(window.MonthlyResults.getDocuments());
    el("annotations-title").textContent=month+" 사용 목적·업무 관련성 입력";
    el("annotations-message").hidden=true;render();el("annotations-dialog").showModal();
  }
  async function save(){
    if(saving || !drafts.size)return;
    const edits=rows.filter(item=>drafts.has(key(item))).map(item=>({documentId:item.file.id,rowKey:item.row.annotationKey,
      expectedRevision:item.value?.revision || "",...drafts.get(key(item))}));
    if(edits.length>1000){el("annotations-message").textContent="한 번에 1,000건까지 저장할 수 있습니다.";el("annotations-message").hidden=false;return;}
    saving=true;render();
    try{
      const documents=await api("/api/imports/annotations",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({month,edits})});
      drafts.clear();selectedKeys.clear();rows=sourceRows(documents);
      el("annotations-bulk-purpose").value="";el("annotations-bulk-relation").value="";
      window.dispatchEvent(new CustomEvent("annotations-saved",{detail:documents}));
      el("annotations-message").textContent="보완 정보를 저장하고 카드·매입 세금계산서 부가세를 재검토했습니다. 월별 결과와 새로 생성하는 엑셀에 반영됩니다.";
      el("annotations-message").classList.remove("error");el("annotations-message").hidden=false;
    }catch(error){el("annotations-message").textContent=error.message;el("annotations-message").classList.add("error");el("annotations-message").hidden=false;}
    finally{saving=false;render();}
  }
  for(const [id,options]of [["annotations-bulk-purpose",purposes.filter(Boolean)],["annotations-bulk-relation",relations]]){
    for(const value of options){const option=document.createElement("option");option.value=value;option.textContent=value;el(id).append(option);}
    el(id).addEventListener("change",updateActions);
  }
  el("annotations-bulk-apply").addEventListener("click",applyBulk);
  el("annotations-clear-selection").addEventListener("click",()=>{selectedKeys.clear();updateActions();});
  el("annotations-select-page").addEventListener("change",()=>{
    const checked=el("annotations-select-page").checked;
    for(const item of filteredRows().slice(page*pageSize,(page+1)*pageSize)){
      if(checked)selectedKeys.add(key(item));else selectedKeys.delete(key(item));
    }
    updateActions();
  });
  el("results-edit-annotations").addEventListener("click",()=>open());
  for(const button of document.querySelectorAll("[data-annotation-state]"))button.addEventListener("click",()=>open({status:button.dataset.annotationState,includeExcluded:false}));
  el("annotations-confirm").addEventListener("click",()=>applyConfirmation("CONFIRM"));
  el("annotations-unconfirm").addEventListener("click",()=>applyConfirmation("UNCONFIRM"));
  el("annotations-save").addEventListener("click",save);el("annotations-close").addEventListener("click",close);
  for(const id of ["annotations-kind","annotations-state","annotations-include-excluded"])el(id).addEventListener("change",()=>{
    const hadSelection=selectedKeys.size>0;selectedKeys.clear();page=0;render();
    if(hadSelection)message("조회 조건을 바꾸어 거래 선택을 해제했습니다. 입력한 미저장 내용은 유지됩니다.");
  });
  el("annotations-previous").addEventListener("click",()=>{page--;render();});el("annotations-next").addEventListener("click",()=>{page++;render();});
  el("annotations-dialog").addEventListener("cancel",event=>{event.preventDefault();close();});
  el("annotations-dialog").addEventListener("click",event=>{
    if(event.target!==el("annotations-dialog"))return;const box=event.target.getBoundingClientRect();
    if(event.clientX<box.left || event.clientX>box.right || event.clientY<box.top || event.clientY>box.bottom)close();
  });
  return {open};
})();
