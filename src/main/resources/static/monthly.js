"use strict";
window.MonthlyResults = (() => {
  const el = id => document.getElementById(id);
  const monthInput = el("results-month");
  const now = new Date();
  let documents = [], revision = 0, exporting = false, reviewing = false;

  function setMonth(year, month) {
    monthInput.value = `${year}-${String(month).padStart(2, "0")}`;
    render();
  }
  function render() {
    const match = /^(\d{4})-(\d{2})$/.exec(monthInput.value);
    const valid = match && monthInput.validity.valid;
    el("results-period").textContent = valid ? `${Number(match[1])}년 ${Number(match[2])}월` : "조회할 월을 선택해 주세요.";
    el("results-previous").disabled = !valid || monthInput.value === "1900-01";
    el("results-next").disabled = !valid || monthInput.value === "9999-12";
    el("results-edit-annotations").disabled=reviewing || exporting || !valid || !documents.some(sourceDocument=>
      sourceDocument.file.kind!=="RECEIPT_PHOTO" && sourceDocument.analysis.rows.some(row=>row.date.startsWith(monthInput.value+"-")));
    el("results-test-lookup").disabled=reviewing || exporting || !valid;
    el("results-clear-test-lookup").disabled=reviewing || exporting || !documents.some(sourceDocument=>
      (sourceDocument.analysis.cardReviews || []).some(tax=>tax.mode==="TEST"));
    AnnotationInputStatus.renderMonthly(documents,valid?monthInput.value:"",reviewing||exporting);
    const monthlyExport=el("results-export-scope").value==="month";
    const hasExportRows=documents.some(sourceDocument=>sourceDocument.file.kind!=="RECEIPT_PHOTO" &&
      sourceDocument.analysis.rows.some(row=>TransactionDuplicates.included(sourceDocument,row) && (!monthlyExport || (valid && row.date.startsWith(monthInput.value+"-")))));
    el("results-export").disabled=exporting || reviewing || !hasExportRows || (monthlyExport && !valid);
    el("results-export-help").textContent=monthlyExport && !valid?"조회할 월을 선택해 주세요.":!hasExportRows?
      (monthlyExport?"선택한 월의 내역이 0건이라 엑셀을 만들 수 없습니다.":"추출 내역이 0건이라 엑셀을 만들 수 없습니다. 등록 자료를 분석해 주세요."):
      "일부 자료가 없어도 다운로드할 수 있습니다. 통합내역과 자료별 시트를 함께 저장합니다.";
    renderRegistration(valid);
    TransactionDuplicates.renderSummary("results-duplicate-summary",valid?documents:[],valid?monthInput.value:"");
    renderAmountValidation(valid);
    CardCancellationReview.render(valid?documents:[],valid?monthInput.value:"");
    InvoiceVatReview.render(valid?documents:[],valid?monthInput.value:"");
    VatDuplicateReview.renderMonthly(valid?documents:[],valid?monthInput.value:"");
    const kindRows = kind => documents.filter(sourceDocument=> sourceDocument.file.kind === kind && sourceDocument.analysis.analyzedAt)
      .flatMap(sourceDocument=> sourceDocument.analysis.rows.filter(row=>TransactionDuplicates.included(sourceDocument,row))).filter(row => valid && row.date.startsWith(monthInput.value + "-"));
    function amount(id, kind, key) {
      const analyzed = documents.some(sourceDocument=> sourceDocument.file.kind === kind && sourceDocument.analysis.rows.length > 0);
      const selected = kindRows(kind);
      const rows = selected.filter(row => row.currency === "KRW");
      const knownCurrency = selected.length === 0 || rows.length > 0;
      el(id).textContent = valid && analyzed && knownCurrency ? rows.reduce((sum, row) => sum + (row[key] ?? 0), 0).toLocaleString("ko-KR") + "원" : "—";
    }
    amount("results-card-total", "CARD_PDF", "amount");
    amount("results-deposit-total", "ACCOUNT_PDF", "deposit");
    amount("results-withdrawal-total", "ACCOUNT_PDF", "withdrawal");
    const invoices = kindRows("TAX_INVOICE");
    el("results-invoice-count").textContent = valid && documents.some(sourceDocument=> sourceDocument.file.kind === "TAX_INVOICE" && sourceDocument.analysis.rows.length > 0)
      ? `매출 ${invoices.filter(row => row.type === "매출").length}건 · 매입 ${invoices.filter(row => row.type === "매입").length}건 · 미지정 ${invoices.filter(row => !["매출", "매입"].includes(row.type)).length}건` : "—";
    const cardReviews=[],cardItems=[];
    for(const sourceDocument of documents.filter(sourceDocument=>sourceDocument.file.kind==="CARD_PDF")){
      const taxes=new Map((sourceDocument.analysis.cardReviews || []).map(tax=>[tax.page+"/"+tax.line+"/"+(tax.sheet || ""),tax]));
      for(const row of sourceDocument.analysis.rows){
        if(!valid || !row.date.startsWith(monthInput.value+"-"))continue;
        const tax=taxes.get(row.page+"/"+row.line+"/"+(row.sheet || ""));
        const item={tax,row,doc:sourceDocument,file:sourceDocument.file.name,cancellation:CardCancellationReview.review(sourceDocument,row),annotation:sourceDocument.annotations?.[row.annotationKey],
          included:TransactionDuplicates.included(sourceDocument,row),duplicate:sourceDocument.duplicateReviews?.[row.annotationKey]};cardItems.push(item);
        if(tax && item.included)cardReviews.push(item);
      }
    }
    const money=value=>value==null?"미기재":value.toLocaleString("ko-KR")+"원";
    const eligibleCardItems=cardItems.filter(item=>item.included);
    const missingVat=eligibleCardItems.filter(item=>item.row.vat==null).length;
    const hasCards=documents.some(sourceDocument=>sourceDocument.file.kind==="CARD_PDF" && sourceDocument.analysis.rows.length>0);
    el("results-vat-total").textContent=valid && hasCards?eligibleCardItems.reduce((sum,item)=>sum+(item.row.vat ?? 0),0).toLocaleString("ko-KR")+"원":"—";
    const completedItems=eligibleCardItems.filter(item=>item.row.amountCompletion?.code==="COMPLETED");
    const computedVatItems=completedItems.filter(item=>item.row.vat==null&&item.row.currency==="KRW");
    el("results-vat-total-note").textContent=(missingVat?`원본 세액 미기재 ${missingVat}건 · 기재된 세액만 합산`:"원본 기재 세액 합계 · 취소·확인 필요 포함")+
      (completedItems.length?" / 차액 보완 "+completedItems.length+"건 · 보완 부가세 "+computedVatItems.reduce((sum,item)=>sum+item.row.amountCompletion.vat,0).toLocaleString("ko-KR")+"원(원본 합계와 별도)":"");
    const body=el("results-vat-rows");body.replaceChildren();
    cardItems.sort((a,b)=>a.row.date.localeCompare(b.row.date));
    for(const item of cardItems.slice(0,200)){
      const tax=item.tax,row=item.row,tr=document.createElement("tr");
      const values=[row.date,row.party,tax?.lookup?.taxType || "미조회",(row.vat==null&&row.amountCompletion?.code==="COMPLETED"?"원본 미기재 / 차액 보완 "+money(row.amountCompletion.vat):money(row.vat)),!item.included || CardCancellationReview.effective(item.doc,row,tax)==null?"—":money(CardCancellationReview.effective(item.doc,row,tax)),
        item.doc.vatDuplicateReviews?.[row.annotationKey]?.label || item.cancellation?.label || tax?.review?.label || "미조회",item.doc.vatDuplicateReviews?.[row.annotationKey]?.reason || (item.cancellation?item.cancellation.reason+(item.cancellation.role==="ORIGINAL" && tax?" / 원거래 검토: "+(tax.displayReason || tax.review.reason):""):null) || tax?.displayReason || tax?.review?.reason || "카드 과세유형·부가세 검토를 실행해 주세요.",tax?(tax.mode==="TEST"?"테스트 조회":tax.mode==="LIVE"?"국세청 실제 조회":"미조회"):"미조회",item.annotation?.purpose || "—",item.annotation?.businessRelation || "미입력",item.annotation?.memo || "—",item.annotation?.description ?? row.description ?? "—",item.duplicate?.label || "집계 포함"];
      values.forEach(value=>{const cell=document.createElement("td");cell.textContent=value;tr.append(cell);});body.append(tr);
    }
    el("results-vat-empty").hidden=cardItems.length>0;
    el("results-vat-count").textContent=cardItems.length>200?`${cardItems.length}건 중 200건 표시 · 전체는 엑셀에서 확인`:`${cardItems.length}건`;
    const tested=cardReviews.filter(item=>item.tax.mode==="TEST").length;
    el("results-vat-source").textContent=cardReviews.length?`테스트 조회 ${tested}건 · 국세청 실제 조회 ${cardReviews.filter(item=>item.tax.mode==="LIVE").length}건 · 미조회 ${cardReviews.filter(item=>!["LIVE","TEST"].includes(item.tax.mode)).length}건 · 카드 내역 기준`:
      "자료 가져오기에서 카드 과세유형·부가세 검토를 실행하세요. 테스트 조회는 가상 응답을 사용합니다.";
    el("results-vat-candidate").textContent=cardReviews.length?eligibleCardItems.filter(item=>item.row.currency==="KRW").reduce((sum,item)=>sum+(CardCancellationReview.effective(item.doc,item.row,item.tax) ?? 0),0).toLocaleString("ko-KR")+"원":"—";
    const excluded=cardReviews.filter(item=>item.tax.review.code==="NON_DEDUCTIBLE");
    el("results-vat-excluded").textContent=cardReviews.length?(excluded.some(item=>item.row.effectiveVat==null)?"세액 미확인 포함":excluded.reduce((sum,item)=>sum+(item.row.effectiveVat ?? 0),0).toLocaleString("ko-KR")+"원"):"—";
    const cardCount=kindRows("CARD_PDF").length;
    el("results-vat-pending").textContent=cardCount?eligibleCardItems.filter(item=>CardCancellationReview.needsReview(item.doc,item.row,item.tax)).length+"건":"—";
    const detail = el("results-analysis-detail"); detail.replaceChildren();
    for (const sourceDocument of documents) {
      for (const issue of sourceDocument.analysis.issues) {
        const item = document.createElement("li");
        item.textContent = sourceDocument.file.name + (issue.sheet ? ` · ${issue.sheet}` : issue.page ? ` · ${issue.page}쪽` : "") + " · " + issue.message;
        detail.append(item);
      }
    }
    for(const item of cardReviews.filter(item=>CardCancellationReview.needsReview(item.doc,item.row,item.tax))){
      const line=document.createElement("li");
      line.textContent=`${item.file} · ${item.row.date} · ${item.row.party} · ${item.tax.mode==="TEST"?"테스트 조회":item.tax.mode==="LIVE"?"실제 조회":"미조회"} · ${item.cancellation?.reason || item.tax.displayReason || item.tax.review.reason}`;
      detail.append(line);
    }
    el("results-review-empty").hidden = detail.childElementCount > 0;
    el("results-review-empty").textContent = documents.some(sourceDocument=> sourceDocument.analysis.analyzedAt)
      ? "등록 자료에서 보고된 추출 오류가 없습니다. 원본과 추출 내용을 확인해 주세요."
      : "자료 가져오기에서 ‘등록 자료 분석’을 실행해 주세요.";
  }
  function renderAmountValidation(valid){
    const items=documents.filter(sourceDocument=>["CARD_PDF","TAX_INVOICE"].includes(sourceDocument.file.kind))
      .flatMap(sourceDocument=>sourceDocument.analysis.rows.filter(row=>valid && row.date.startsWith(monthInput.value+"-"))
        .map(row=>({row,file:sourceDocument.file,check:row.amountValidation})));
    const count=code=>items.filter(item=>item.check?.code===code).length;
    const notices=items.filter(item=>item.check?.notice).length;
    el("results-amount-summary").textContent=`총 ${items.length}건 · 일치 ${count("MATCH")}건 · 차액 보완 ${count("COMPLETED")}건 · 불일치 ${count("MISMATCH")}건 · 정보 부족 ${count("MISSING")}건 · 기타 확인 ${items.filter(item=>!item.check || item.check.code==="OUT_OF_RANGE").length}건 · 취소/수정 안내 ${notices}건`;
    const selected=items.filter(item=>el("results-amount-filter").value!=="review" || item.check?.code!=="MATCH" || item.check?.notice)
      .sort((a,b)=>a.row.date.localeCompare(b.row.date));
    const body=el("results-amount-rows");body.replaceChildren();
    const money=value=>value==null?"미기재":value.toLocaleString("ko-KR");
    for(const {row,file,check} of selected.slice(0,200)){
      const tr=document.createElement("tr");
      const place=file.name+" · "+(row.sheet?row.sheet+" · ":row.page+"쪽 · ")+row.line+"행";
      const values=[row.date,file.kind==="CARD_PDF"?"법인카드":"세금계산서 · "+(row.type || "구분 미확인"),row.party,
        (row.amountCompletion?.code==="COMPLETED"&&row.supply==null?"원본 미기재 / 차액 보완 "+money(row.amountCompletion.supply):money(row.supply)),
        (row.amountCompletion?.code==="COMPLETED"&&row.vat==null?"원본 미기재 / 차액 보완 "+money(row.amountCompletion.vat):money(row.vat)),money(row.amount),row.currency || "미확인",check?.label || "검증 결과 없음",
        check?.difference==null?"—":money(check.difference),check?[check.reason,check.notice].filter(Boolean).join(" · "):"프로그램을 재시작한 뒤 다시 확인해 주세요.",place];
      values.forEach((value,index)=>{
        const td=document.createElement("td");td.textContent=value;
        if(index===7 && check?.code!=="MATCH")td.className="amount-check-review";
        tr.append(td);
      });body.append(tr);
    }
    const empty=el("results-amount-empty");
    empty.hidden=selected.length>0 && selected.length<=200;
    empty.textContent=selected.length>200?`${selected.length}건 중 200건 표시 · 전체 검증 결과는 엑셀에서 확인하세요.`:
      items.length?"현재 표시 조건에 해당하는 내역이 없습니다.":"선택한 월에 검증할 카드·세금계산서 내역이 없습니다.";
  }
  function renderRegistration(valid){
    const body=el("results-registration-rows");body.replaceChildren();
    for(const [kind,label] of [["CARD_PDF","법인카드"],["ACCOUNT_PDF","계좌 입출금"],["TAX_INVOICE","세금계산서"],["RECEIPT_PHOTO","영수증 사진"]]){
      const files=documents.filter(sourceDocument=>sourceDocument.file.kind===kind);
      const selected=files.map(sourceDocument=>({sourceDocument,rows:sourceDocument.analysis.rows.filter(row=>valid && row.date.startsWith(monthInput.value+"-"))}));
      const count=selected.reduce((sum,item)=>sum+item.rows.length,0);
      const photo=kind==="RECEIPT_PHOTO";
      const unassigned=files.filter(sourceDocument=>!sourceDocument.analysis.analyzedAt ||
        sourceDocument.analysis.status!=="READY" || sourceDocument.analysis.rows.some(row=>!row.date)).length;
      const state=!files.length?"등록 자료 없음":photo?"등록됨 · 월 연결 전":!valid?"월 선택 필요":count?
        `${count}건 · 해당 파일 ${selected.filter(item=>item.rows.length).length}개`:"선택 월 추출 내역 없음";
      const note=photo?"선택 자료 · 전체 등록 수 · 거래일 연결 전":unassigned?
        `전체 등록 중 분석 대기·확인 필요 ${unassigned}개 · 월 귀속 확인 필요`:"추출된 거래일·작성일 기준";
      const tr=document.createElement("tr");
      for(const value of [label,files.length+"개",state,note]){
        const td=document.createElement("td");td.textContent=value;tr.append(td);
      }
      body.append(tr);
    }
  }
  async function refresh() {
    if(reviewing)return;
    const current = ++revision;
    try {
      const result = await api("/api/imports/analysis");
      if (current !== revision) return;
      documents = result; render(); el("results-error").hidden = true;
    } catch (error) {
      if (current !== revision) return;
      documents = []; render();
      el("results-error").textContent = "분석 결과를 불러오지 못했습니다. " + error.message;
      el("results-error").hidden = false;
    }
  }
  async function applyTestLookup(){
    if(reviewing || el("results-test-lookup").disabled)return;
    reviewing=true;render();el("results-test-lookup").textContent="테스트 조회 적용 중…";
    const current=++revision;
    try{
      const result=await api("/api/imports/card-vat/test-month?month="+encodeURIComponent(monthInput.value),{method:"POST"});
      if(current!==revision)return;
      documents=result;
      render();el("results-error").hidden=true;
    }catch(error){
      if(current===revision){el("results-error").textContent=error.message;el("results-error").hidden=false;}
    }finally{reviewing=false;el("results-test-lookup").textContent="테스트 조회 적용";render();await refresh();}
  }
  async function clearTestLookup(){
    if(reviewing || el("results-clear-test-lookup").disabled)return;
    if(!window.confirm("직접 생성한 모든 월의 개발 테스트 내역과 테스트 조회 결과를 비웁니다.\n등록한 엑셀·PDF·사진 원본과 추출 내역, 현재 저장된 실제 조회 결과는 유지됩니다. 계속할까요?"))return;
    reviewing=true;render();el("results-clear-test-lookup").textContent="테스트 조회 비우는 중…";
    const current=++revision;
    try{
      const result=await api("/api/imports/card-vat/clear-test",{method:"POST"});
      if(current!==revision)return;
      documents=result;render();el("results-error").hidden=true;
    }catch(error){
      if(current===revision){el("results-error").textContent=error.message;el("results-error").hidden=false;}
    }finally{
      reviewing=false;el("results-clear-test-lookup").textContent="테스트 조회 비우기";render();await refresh();
    }
  }
  async function exportWorkbook() {
    if (exporting || el("results-export").disabled) return;
    exporting = true; render(); el("results-export").textContent = "엑셀 만드는 중…";
    try {
      const month = el("results-export-scope").value === "month" ? monthInput.value : "";
      const path="/api/imports/export.xlsx";
      const response = await fetch(path + (month ? "?month=" + encodeURIComponent(month) : ""));
      if (!response.ok) {
        const error=await response.json().catch(()=>({}));
        throw new Error(error.message || "엑셀 생성에 실패했습니다. 다시 시도해 주세요.");
      }
      const blob = await response.blob(), url = URL.createObjectURL(blob);
      const link = document.createElement("a"); link.href = url; link.download = "추출내역_" + (month || "전체") + ".xlsx";
      document.body.append(link); link.click(); link.remove();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
      el("results-error").hidden = true;
    } catch (error) { el("results-error").textContent = error.message; el("results-error").hidden = false; }
    finally { exporting = false; el("results-export").textContent = "엑셀 만들기"; render(); }
  }
  function moveMonth(offset) {
    if (!monthInput.value || !monthInput.validity.valid) return;
    const [year, month] = monthInput.value.split("-").map(Number);
    const date = new Date(year, month - 1 + offset, 1);
    setMonth(date.getFullYear(), date.getMonth() + 1);
  }
  function init() {
    setMonth(now.getFullYear(), now.getMonth() + 1);
    monthInput.addEventListener("change", render);
    el("results-amount-filter").addEventListener("change",render);
    el("results-test-lookup").addEventListener("click",applyTestLookup);
    el("results-clear-test-lookup").addEventListener("click",clearTestLookup);
    el("results-export-scope").addEventListener("change", render);
    el("results-export").addEventListener("click", exportWorkbook);
    el("results-previous").addEventListener("click", () => moveMonth(-1));
    el("results-next").addEventListener("click", () => moveMonth(1));
    el("results-current").addEventListener("click", () => setMonth(now.getFullYear(), now.getMonth() + 1));
    el("results-import").addEventListener("click", () => ImportHome.showView("imports"));
    window.addEventListener("file-currency-changed",event=>{++revision;documents=event.detail;render();});
    window.addEventListener("vat-duplicates-changed",event=>{++revision;documents=event.detail;render();});
    window.addEventListener("annotations-saved",event=>{++revision;documents=event.detail;render();});
    window.addEventListener("card-cancellations-changed",event=>{++revision;documents=event.detail;render();});
    window.addEventListener("transaction-duplicates-changed",event=>{++revision;documents=event.detail;render();});
    window.addEventListener("imports-changed", event => {
      if(event.detail?.deletedId){
        ++revision;
        documents=documents.filter(sourceDocument=>sourceDocument.file.id!==event.detail.deletedId);
        render();
      }
      refresh();
    });
    window.addEventListener("workspace-view", event => { if (event.detail === "monthly") refresh(); });
    refresh();
  }
  return { init, getDocuments:()=>documents, refresh };
})();
MonthlyResults.init();
