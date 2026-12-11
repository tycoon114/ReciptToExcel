// 숫자 입력칸에서 휠로 금액이 증감하지 않도록 기본 동작 전에 포커스를 해제합니다.
// 휠 자체는 차단하지 않아 화면·창 스크롤은 유지하며 동적 숫자 입력칸에도 적용합니다.
document.addEventListener("wheel",event=>{
  const input=event.target instanceof Element?event.target.closest('input[type="number"]'):null;
  if(input&&document.activeElement===input)input.blur();
},{capture:true,passive:true});

// 화면 처리 진입점: 설정 조회 → 장부 목록 표시 → 사진 업로드·검토·저장 순서로 서버 API와 연결합니다.
"use strict";
const $ = id => document.getElementById(id);
// rows는 현재 조회 결과입니다. 목록 요청과 사진 작업의 진행 상태를 분리해 중복 동작을 줄입니다.
let config, rows = [], uploading = false, loadRevision = 0, photoBusy = false, editorSaving = false;
// 검토 폼의 입력 ID는 edit-필드명 규칙을 따르며, 서버 ExpenseInput과 같은 이름을 사용합니다.
const fields = ["receiptDate","receiptTime","vendor","businessNumber","category","description","amount","supplyAmount","vatAmount","paymentMethod","approvalNumber","ownerName","department","note","vendorAddress","productNames"];
let editorStatus = "REVIEW", editorSnapshot = "", productNamesManual=false;
const editorValues = () => JSON.stringify([fields.map(field => $("edit-"+field).value.trim()),productNamesManual]);
const money = n => n == null ? "미확인" : new Intl.NumberFormat("ko-KR").format(n);
// 변경 요청 표시 헤더와 JSON 오류 처리를 한곳에 모읍니다. 이 헤더는 로그인 인증 수단은 아닙니다.
async function api(path, options = {}) {
  const response = await fetch(path, {...options, headers: {"X-Receipt-Client":"local-app", ...options.headers}});
  const data = await response.json().catch(() => ({}));
  if (!response.ok) {
    const error = new Error(data.message || `요청 실패 (${response.status}). 입력과 연결 상태를 확인해 주세요.`);
    error.code = data.code; error.existingFile = data.existingFile;
    throw error;
  }
  return data;
}
// 성공 안내와 오류 안내는 같은 알림 영역을 사용하며 스타일과 접근성 상태를 함께 갱신합니다.
function notice(message, error = false) { $("notice").textContent = message; $("notice").classList.toggle("error", error); $("notice").hidden = false; }
// 서버가 제공한 분류·결제수단 목록을 선택지로 넣어 화면과 저장 검증의 값이 어긋나지 않게 합니다.
function options(select, values) { for (const value of values) { const option = document.createElement("option"); option.value = value; option.textContent = value; select.append(option); } }
// 지출 내역은 현재 달이 기본이며, 날짜 미확인 보기에서도 선택한 월은 기억합니다.
let expenseUndatedView=false;
function currentExpenseMonth(){const d=new Date();return String(d.getFullYear()).padStart(4,"0")+"-"+String(d.getMonth()+1).padStart(2,"0");}
let selectedExpenseMonth=currentExpenseMonth();
function ensureExpenseMonth(){
  const value=$("filter-month").value;
  if(/^[0-9]{4}-(0[1-9]|1[0-2])$/.test(value)&&Number(value.slice(0,4))>0)selectedExpenseMonth=value;
  else $("filter-month").value=selectedExpenseMonth;
  return selectedExpenseMonth;
}
function updateExpenseScope(){
  const month=ensureExpenseMonth(),[year,number]=month.split("-").map(Number);
  $("expense-undated").setAttribute("aria-pressed",String(expenseUndatedView));
  $("expense-date-scope").textContent=expenseUndatedView
    ?"날짜 미확인 내역입니다. 날짜를 입력·저장하면 해당 월로 이동합니다. 월별 조회로 돌아가려면 이번 달 또는 이전·다음 달을 누르세요."
    :`${year}년 ${number}월 지출 내역 · 합계와 건수는 현재 조회 조건 기준입니다. 다른 달의 자료는 조회 월을 바꿔 확인하세요.`;
  const params=filters();params.delete("status");params.delete("undated");
  $("export-link").href=expenseUndatedView?"#":"/api/export.xlsx?"+params;
  $("export-link").setAttribute("aria-disabled",String(expenseUndatedView));
  $("export-link").tabIndex=expenseUndatedView?-1:0;
  $("export-link").title=expenseUndatedView?"월별 조회로 돌아가서 선택 월 엑셀을 받으세요.":`${year}년 ${number}월 · 현재 조건의 확정 건${$("filter-status").value==="UNPOSTED"?" · 미기장 필터는 적용하지 않음":""}`;
  $("export-all-link").title="조회 조건과 관계없이 모든 기간·증빙의 확정 건";
}
function moveExpenseMonth(offset){
  const [year,month]=ensureExpenseMonth().split("-").map(Number),date=new Date();
  date.setDate(1);date.setFullYear(year,month-1+offset,1);
  if(date.getFullYear()<1||date.getFullYear()>9999)return;
  selectedExpenseMonth=String(date.getFullYear()).padStart(4,"0")+"-"+String(date.getMonth()+1).padStart(2,"0");
  $("filter-month").value=selectedExpenseMonth;expenseUndatedView=false;
  load().catch(e=>notice(e.message,true));
}
// 조회와 선택 월 엑셀은 월·분류·검색·정렬 값을 공유합니다.
function filters() { return new URLSearchParams({month:ensureExpenseMonth(),undated:String(expenseUndatedView),category:$("filter-category").value,status:$("filter-status").value,query:$("filter-query").value.trim(),sort:$("filter-sort").value,documentType:$("filter-documentType").value}); }
// 빠르게 필터를 바꿔도 늦게 도착한 과거 응답이 최신 목록을 덮어쓰지 않게 요청 번호를 비교합니다.
async function load() {
  const revision = ++loadRevision;
  updateExpenseScope();
  const params=filters(),countParams=new URLSearchParams({documentType:$("filter-documentType").value});
  const unpostedOnly=params.get("status")==="UNPOSTED";
  if(unpostedOnly)params.delete("status");
  const [result,bookEntries,undated] = await Promise.all([api("/api/expenses?"+params),api("/api/bookkeeping/entries"),api("/api/expenses/undated-count?"+countParams)]);
  if (revision !== loadRevision) return;
  BookkeepingUI.setEntries(bookEntries);
  const postedIds=new Set(bookEntries.filter(entry=>entry.status==="POSTED").map(entry=>entry.expenseId));
  const unposted=result.filter(expense=>!postedIds.has(expense.id));
  $("unposted-summary").textContent=`${unpostedOnly?"미기장만 보기":"현재 조회 조건의 미기장"} · ${unposted.length}건 · 입력 금액 합계 ${money(unposted.reduce((sum,expense)=>sum+(expense.amount??0),0))}원${unposted.some(expense=>expense.amount==null)?` · 금액 미확인 ${unposted.filter(expense=>expense.amount==null).length}건`:""} · 검토 대기·중복 의심·중복 제외·기장 취소 후 미기장 포함 · 장부 집계 금액과 다를 수 있습니다.${unpostedOnly?" · 이 필터는 화면 조회에만 적용되며 엑셀은 기존 확정 건 범위로 다운로드합니다.":""}`;
  rows = unpostedOnly?unposted:result; render();BookkeepingUI.renderJournal();
  $("expense-undated").textContent=`날짜 미확인 ${undated.count}건`;
}
// OCR와 입력 문구는 HTML로 해석하지 않고 textContent로 표시합니다.
function cell(value, className) { const td = document.createElement("td"); td.textContent = value; if(className) td.className = className; return td; }
// 현재 조회 결과를 그립니다. 합계에는 확정 건만 더하고 검토 건은 별도로 셉니다.
function render() {
  const body = $("ledger-body"); body.replaceChildren();
  let amount = 0, confirmed = 0, review = 0, suspected = 0;
  for(const expense of rows) {
    const state=expense.duplicateState||"NONE";
    if(state==="SUSPECTED")suspected++;
    else if(state!=="EXCLUDED"){if(expense.status === "CONFIRMED") { amount += expense.amount || 0; confirmed++; } else review++;}
    const tr = document.createElement("tr");
    if(state==="SUSPECTED")tr.className="duplicate-suspected-row";
    if(state==="EXCLUDED")tr.className="duplicate-excluded-row";
    const date = cell(expense.receiptDate || "날짜 미확인"); if(expense.receiptTime){const time=document.createElement("small");time.textContent=expense.receiptTime;date.append(time);} tr.append(date);
    const vendor = cell(expense.vendor || "거래처 미확인"); const kind=document.createElement("small");kind.className="document-kind";kind.textContent=expense.documentType==="TAX_INVOICE" || expense.taxInvoice?"세금계산서":"영수증";vendor.append(kind); const description = document.createElement("small"); description.textContent = expense.description || "적요를 입력해 주세요"; vendor.append(description);
    if(expense.productNames){const names=document.createElement("small");names.textContent="구입 품명: "+expense.productNames.replaceAll("\n"," / ");vendor.append(names);} tr.append(vendor);
    if(expense.businessLookup){const tax=document.createElement("small");tax.textContent=expense.businessLookup.taxType;vendor.append(tax);}
    if(expense.businessNumber){const number=document.createElement("small");number.textContent="사업자번호 "+expense.businessNumber;vendor.append(number);}
    if(expense.pdfHash){const source=document.createElement("small");source.textContent=`PDF · ${expense.pdfPage}/${expense.pdfPageCount}쪽`;source.title=expense.originalName;vendor.append(source);}
    const category = cell(""); const tag = document.createElement("span"); tag.className="category-tag"; tag.textContent=expense.category; category.append(tag); tr.append(category);
    const note = cell(expense.note || "—"); note.title=expense.note;
    const payment = cell(expense.paymentMethod), approval = document.createElement("small");
    approval.textContent=expense.approvalNumber?"승인번호 "+expense.approvalNumber:""; payment.append(approval);
    tr.append(note,payment,cell(money(expense.amount)+(expense.amount==null?"":" 원"),"numeric"));
    const status = cell(""); const badge = document.createElement("span");
    badge.className="badge"+(state==="SUSPECTED"?" duplicate-suspected":state==="EXCLUDED"?" duplicate-excluded":expense.status==="CONFIRMED"?"":" review");
    badge.textContent=state==="SUSPECTED"?"⚠ 중복 의심":state==="EXCLUDED"?"중복 제외":expense.status==="CONFIRMED"?"확정":"검토 대기";
    status.append(badge); tr.append(status,BookkeepingUI.statusCell(expense));
    const action=cell(""); const button=document.createElement("button"); button.className="text-button"; button.textContent="검토 →"; button.setAttribute("aria-label",(expense.vendor||"영수증")+" 검토"); action.append(button); tr.append(action);
    tr.addEventListener("click",()=>openEditor(expense)); body.append(tr);
  }
  $("total-amount").replaceChildren(document.createTextNode(money(amount))); const unit=document.createElement("span"); unit.textContent=" 원"; $("total-amount").append(unit);
  $("confirmed-count").textContent=confirmed+" 건"; $("review-count").textContent=review+" 건"; $("row-count").textContent=rows.length;
  $("duplicate-overview").hidden=suspected===0;$("duplicate-overview-text").textContent=`현재 목록의 중복 의심 ${suspected}건 · 원본을 비교한 뒤 별개 거래로 확인하거나 중복으로 제외해 주세요.`;
  $("empty-state").hidden=rows.length>0;
  $("empty-state").querySelector("h3").textContent=filters().get("query") || filters().get("month") || filters().get("category") || filters().get("status")?"조회 조건에 맞는 내역이 없습니다":"첫 영수증을 등록해 보세요";
}
// 선택 내역을 검토 폼에 채웁니다. 사진 주소에 버전을 넣어 회전 후 최신 이미지가 보이게 합니다.
function openEditor(expense) {
  $("edit-id").value=expense.id; $("edit-version").value=expense.version;
  for(const field of fields) $("edit-"+field).value=expense[field]??"";
  $("receipt-preview").hidden=!expense.imagePath; $("original-link").hidden=!expense.imagePath; $("no-image").hidden=!!expense.imagePath;
  $("photo-tools").hidden=!expense.imagePath;
  $("pdf-original-link").hidden=!expense.pdfHash;
  if(expense.pdfHash){$("pdf-original-link").href=`/api/expenses/${expense.id}/pdf`;$("pdf-original-link").textContent=`원본 PDF 내려받기 · ${expense.pdfPage}/${expense.pdfPageCount}쪽`;}else $("pdf-original-link").removeAttribute("href");
  if(expense.imagePath) { $("receipt-preview").src=`/api/expenses/${expense.id}/image?v=${expense.version}`; $("original-link").href=`/api/expenses/${expense.id}/image?v=${expense.version}`; } else $("receipt-preview").removeAttribute("src");
  $("analysis-source").textContent=expense.analysisSource==="OLLAMA"?"로컬 AI 분석":expense.analysisSource==="TAX_INVOICE"?"세금계산서 · 문서 분석":expense.analysisSource==="OCR_RULES"?"기본 모드 · Windows OCR + 규칙 분류":"직접 입력";
  $("analysis-message").textContent=expense.analysisMessage; $("ocr-text").textContent=expense.ocrText||"인식된 원문이 없습니다."; $("edit-error").hidden=true; $("edit-feedback").textContent="";
  productNamesManual=!!expense.productNamesEdited;
  $("product-names-ocr").textContent=expense.products?.extracted||"추출한 품명이 없습니다. 원본을 보고 직접 입력할 수 있습니다.";
  productNamesMessage();
  InvoiceUI.open(expense);DuplicateUI.open(expense);BookkeepingUI.open(expense);NtsUI.open(expense);
  $("receipt-region-open").hidden=!!expense.taxInvoice||!expense.imagePath;
  window.ReceiptRegionUI?.resetAmounts();
  editorStatus=expense.status; editorSnapshot=editorValues();
  if(!$("editor").open) $("editor").showModal();
}
function productNamesMessage(){
  $("product-names-note").textContent=productNamesManual?"직접 수정 · 저장하면 사진을 다시 읽어도 유지됩니다. 빈칸으로 저장한 경우도 유지됩니다.":"자동 추출 · 원본을 대조하고 한 줄에 품명 하나씩 수정하세요. 금액 합계에는 사용하지 않습니다.";
}
$("edit-productNames").addEventListener("input",()=>{productNamesManual=true;productNamesMessage();});
// 사진과 PDF를 순서대로 처리합니다. PDF는 한 페이지를 한 영수증으로 등록하고 페이지별 진행·실패를 표시합니다.
async function upload(files) {
  if(uploading || !files.length) return;
  const documentType=DocumentForms.kind(),documentLabel=DocumentForms.label();
  uploading=true; $("receipt-files").disabled=true;DocumentForms.busy(true);
  const selected=Array.from(files); let saved=0, duplicate=0, units=0, suspected=0; const errors=[],results=[],typeNotices=[]; let latest;
  const hint=$("upload-hint").value.trim();
  const record=result=>{units++;results.push(result);if(result.duplicate){duplicate++;const originalKind=result.expense.taxInvoice?"TAX_INVOICE":"RECEIPT";if(originalKind!==documentType)typeNotices.push(`#${result.expense.id}은 이미 ${originalKind==="TAX_INVOICE"?"세금계산서":"영수증"}로 등록된 파일입니다. 기존 문서 종류를 유지했습니다.`);}else{saved++;latest=result.expense;if(result.expense.duplicateState==="SUSPECTED")suspected++;}};
  try {
    for(let i=0;i<selected.length;i++) {
      const file=selected[i], isPdf=file.type==="application/pdf" || /\.pdf$/i.test(file.name);
      $("upload-label").textContent=`${i+1} / ${selected.length} · ${isPdf?"PDF 검사":"인식"} 중…`;
      notice(`${file.name} · ${isPdf?"PDF 페이지를 확인":"사진을 인식"}하고 있습니다. `+(config.aiEnabled?"로컬 AI는 한 페이지당 최대 약 3분이 걸릴 수 있습니다.":"잠시 기다려 주세요."));
      const limit=isPdf?25:10;
      if(file.size>limit*1024*1024) { errors.push(`${file.name}: ${limit}MB 초과`); continue; }
      const data=new FormData(); data.append("file",file); data.append("hint",hint); data.append("documentType",documentType);
      try {
        if(isPdf){
          const document=await api("/api/receipts/pdf",{method:"POST",body:data});
          try {
            for(let page=1;page<=document.pageCount;page++){
              $("upload-label").textContent=`PDF ${page} / ${document.pageCount}쪽 · 인식 중…`;
              notice(`${file.name} · ${page}/${document.pageCount}쪽 처리 중입니다. 한 페이지를 ${documentLabel} 한 건으로 등록합니다.`);
              try {record(await api(`/api/receipts/pdf/${document.hash}/pages/${page}`,{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({hint,documentType})}));}
              catch(error){errors.push(`${file.name} · ${page}쪽: ${error.message}`);}
            }
          } finally {
            // 성공한 페이지가 있으면 원본은 보존합니다. 전부 실패했을 때만 연결 없는 PDF를 정리합니다.
            try {await api(`/api/receipts/pdf/${document.hash}/finish`,{method:"POST"});}
            catch(error){errors.push(`${file.name} · PDF 정리: ${error.message}`);}
          }
        }else{
          const result=await api("/api/receipts",{method:"POST",body:data});record(result);
        }
      }
      catch(error) { errors.push(file.name+": "+error.message); }
    }
    await load();
    DuplicateUI.notifyUpload(results);
    notice(
        `신규 등록 ${saved}건 · 동일 파일 중복 제외 ${duplicate}건` + (suspected?` · 중복 의심 ${suspected}건 (확정 전 확인 필요)`:"") +
        (typeNotices.length?"\n"+typeNotices.join("\n"):"")+(errors.length ? "\n" + errors.join("\n") : ""),
        errors.length > 0 || suspected > 0
    );
    if(selected.length===1 && units===1 && errors.length===0 && latest) openEditor(latest);
  } catch(error) { notice(error.message,true); }
  finally { uploading=false; $("receipt-files").disabled=false; $("receipt-files").value=""; DocumentForms.busy(false);DocumentForms.resetLabel();BookkeepingUI.applyLocks();DuplicateUI.applyLocks(); }
}
// 파일 선택과 끌어 놓기는 같은 업로드 함수로 연결합니다. 브라우저의 파일 열기 기본 동작은 막습니다.
$("receipt-files").addEventListener("change",e=>upload(e.target.files));
const drop=$("dropzone");
drop.addEventListener("dragover",e=>{e.preventDefault();drop.classList.add("dragging");}); drop.addEventListener("dragleave",()=>drop.classList.remove("dragging")); drop.addEventListener("drop",e=>{e.preventDefault();drop.classList.remove("dragging");upload(e.dataTransfer.files);});
window.addEventListener("dragover",e=>e.preventDefault()); window.addEventListener("drop",e=>e.preventDefault());
// 조회·초기화·수동 입력 등 목록 화면의 사용자 동작을 연결합니다.
$("filters").addEventListener("submit",e=>{e.preventDefault();load().catch(e=>notice(e.message,true));});
$("reset-button").addEventListener("click",()=>{
  $("filters").reset();expenseUndatedView=false;selectedExpenseMonth=currentExpenseMonth();$("filter-month").value=selectedExpenseMonth;
  load().catch(e=>notice(e.message,true));
});
$("filter-month").addEventListener("change",()=>{ensureExpenseMonth();expenseUndatedView=false;load().catch(e=>notice(e.message,true));});
$("expense-prev-month").addEventListener("click",()=>moveExpenseMonth(-1));
$("expense-next-month").addEventListener("click",()=>moveExpenseMonth(1));
$("expense-this-month").addEventListener("click",()=>{selectedExpenseMonth=currentExpenseMonth();$("filter-month").value=selectedExpenseMonth;expenseUndatedView=false;load().catch(e=>notice(e.message,true));});
$("expense-undated").addEventListener("click",()=>{
  expenseUndatedView=true;$("filter-category").value="";$("filter-status").value="";$("filter-query").value="";
  load().catch(e=>notice(e.message,true));
});
$("export-link").addEventListener("click",e=>{if($("export-link").getAttribute("aria-disabled")==="true"){e.preventDefault();notice("월별 조회로 돌아가서 선택 월 엑셀을 받아 주세요.");}});
for(const id of ["filter-documentType","filter-category","filter-status","filter-sort"]) $(id).addEventListener("change",()=>load().catch(e=>notice(e.message,true)));
$("refresh-button").addEventListener("click",()=>load().catch(e=>notice(e.message,true)));
$("manual-button").addEventListener("click",async()=>{try { const expense=await api("/api/expenses?"+new URLSearchParams({documentType:DocumentForms.kind()}),{method:"POST"}); await load(); openEditor(expense); } catch(e) { notice(e.message,true); }});
document.querySelectorAll(".close-editor").forEach(b=>b.addEventListener("click",()=>{if(!editorSaving && !photoBusy && !BookkeepingUI.isBusy() && !DuplicateUI.isBusy() && !NtsUI.isBusy())$("editor").close();}));
$("editor").addEventListener("cancel",e=>{if(editorSaving || photoBusy || BookkeepingUI.isBusy() || DuplicateUI.isBusy() || NtsUI.isBusy())e.preventDefault();});
// 바깥에서 누르고 놓은 경우에만 저장 후 닫아 폼 안의 드래그를 닫기로 오인하지 않습니다.
function outsideEditor(event) {
  const dialog=$("editor"), box=dialog.getBoundingClientRect();
  return event.target===dialog && (event.clientX<box.left || event.clientX>box.right
      || event.clientY<box.top || event.clientY>box.bottom);
}
let editorOutsidePress=false;
$("editor").addEventListener("pointerdown",event=>{
  editorOutsidePress=event.button===0 && outsideEditor(event);
});
$("editor").addEventListener("pointercancel",()=>{editorOutsidePress=false;});
$("editor").addEventListener("click",event=>{
  const close=editorOutsidePress && outsideEditor(event);
  editorOutsidePress=false;
  if(close) void saveAndCloseEditor();
});
async function saveAndCloseEditor() {
  if(editorSaving || photoBusy || NtsUI.isBusy() || BookkeepingUI.isBusy() || DuplicateUI.isBusy())return;
  if(editorValues()===editorSnapshot && !InvoiceUI.isDirty()){$("editor").close();return;}
  // 검토 대기는 필수 항목이 빈 초안도 허용하고, 숫자 입력 오류는 저장 전에 표시합니다.
  const badNumber=Array.from($("edit-form").querySelectorAll("input")).find(node=>node.validity.badInput);
  if(badNumber){badNumber.reportValidity();return;}
  if(editorStatus==="CONFIRMED" && !$("edit-form").reportValidity())return;
  editorSaving=true;
  const controls=Array.from($("editor").querySelectorAll("button,input,select,textarea"));
  const previous=controls.map(node=>node.disabled);
  controls.forEach(node=>node.disabled=true);
  $("edit-error").hidden=true; $("edit-feedback").textContent="저장 중…";
  try {
    await saveEditor(editorStatus);
    $("editor").close();
    notice("입력 내용을 저장했습니다.");
    try{await load();}catch(error){notice("저장은 완료했지만 목록을 갱신하지 못했습니다. "+error.message,true);}
  } catch(error) {
    $("edit-feedback").textContent="";
    $("edit-error").textContent=error.message;
    $("edit-error").hidden=false;
  } finally {
    editorSaving=false;
    controls.forEach((node,index)=>node.disabled=previous[index]);
    BookkeepingUI.applyLocks(); DuplicateUI.applyLocks();
  }
}
// 회전은 입력 초안을 모두 보존하고, 재인식은 직접 작성한 문맥을 보존하면서 추출 필드만 갱신합니다.
async function photoAction(action, quarterTurns=0) {
  if(InvoiceUI.isDirty()){notice("수정한 세금계산서 품목을 먼저 저장해 주세요.",true);return;}
  if(photoBusy || editorSaving)return;
  if(action==="reanalyze" && !confirm("날짜·거래 시간·거래처·사업자번호·주소·계정과목·금액·결제수단·승인번호를 다시 인식하고 검토 대기로 변경합니다. 직접 작성한 적요·비고·사용자·부서·구입 품명은 유지합니다. 이전 오분류의 ‘도서 구입’ 기본값은 재검토합니다. 진행할까요?"))return;
  // 저장 전의 입력도 보호합니다. 빈 문맥은 재인식 결과가 제안한 값을 받을 수 있게 제외합니다.
  const draftProductManual=productNamesManual;
  const preserved=action==="rotate"?fields:["description","note","ownerName","department"];
  const draft=Object.fromEntries(preserved.filter(field=>action==="rotate" || $("edit-"+field).value.trim()!=="").map(field=>[field,$("edit-"+field).value]));
  if(action==="reanalyze"&&draftProductManual)draft.productNames=$("edit-productNames").value;
  const id=$("edit-id").value, version=Number($("edit-version").value);
  const hint=$("edit-description").value.trim();
  photoBusy=true;
  // 사진 작업 중 중복 저장·회전·닫기를 줄이고 성공·실패와 무관하게 마지막에 조작을 다시 허용합니다.
  const controls=Array.from($("editor").querySelectorAll("button,input,select,textarea"));controls.forEach(control=>control.disabled=true);
  $("analysis-message").textContent=action==="rotate"?"사진 방향을 저장하고 있습니다…":"사진을 다시 읽고 있습니다. 잠시 기다려 주세요…";
  try {
    const expense=await api(`/api/expenses/${id}/${action}`,{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({version,quarterTurns,hint})});
    // 서버가 이전 오분류의 기본 문구를 비웠다면, 화면 초안이 그 문구를 다시 덮어쓰지 않게 합니다.
    if(action==="reanalyze" && expense.category!=="도서인쇄비") {
      for(const field of ["description","note"]) if(draft[field]==="도서 구입" && expense[field]==="") delete draft[field];
    }
    await load();openEditor(expense);
    for(const [field,value] of Object.entries(draft))$("edit-"+field).value=value;
    productNamesManual=productNamesManual||draftProductManual;productNamesMessage();
    if(action==="rotate")$("analysis-message").textContent="사진 방향을 저장했습니다. ‘사진 다시 읽기’로 인식을 다시 실행할 수 있습니다.";
  } catch(error) {$("edit-error").textContent=error.message;$("edit-error").hidden=false;}
  finally {photoBusy=false;controls.forEach(control=>control.disabled=false);BookkeepingUI.applyLocks();}
}
$("rotate-left").addEventListener("click",()=>photoAction("rotate",-1));
$("rotate-right").addEventListener("click",()=>photoAction("rotate",1));
$("reanalyze-button").addEventListener("click",()=>photoAction("reanalyze"));
// 응답의 최신 버전·공제 검토·조회 사본을 같은 창에 반영합니다. 저장 상태는 호출자가 지정합니다.
async function saveEditor(status) {
  const data={version:Number($("edit-version").value),status};
  for(const field of fields) { const value=$("edit-"+field).value.trim(); data[field]=["amount","supplyAmount","vatAmount"].includes(field)?(value===""?null:Number(value)):value; }
  data.taxInvoice=InvoiceUI.value();
  data.productNamesEdited=productNamesManual;
  const saved=await api("/api/expenses/"+$("edit-id").value,{method:"PUT",headers:{"Content-Type":"application/json"},body:JSON.stringify(data)});
  openEditor(saved);
  return saved;
}
// 저장해도 검토 창을 닫지 않습니다. 요청 중 입력을 잠가 늦은 응답이 새 입력을 덮어쓰지 않게 합니다.
$("edit-form").addEventListener("submit",async e=>{
  e.preventDefault();
  if(editorSaving || photoBusy || NtsUI.isBusy() || BookkeepingUI.isBusy() || DuplicateUI.isBusy())return;
  if(!$("edit-form").reportValidity())return;
  const status=e.submitter?.value||"REVIEW";
  editorSaving=true;
  const controls=Array.from($("editor").querySelectorAll("button,input,select,textarea")),previous=controls.map(node=>node.disabled);
  controls.forEach(node=>node.disabled=true); $("edit-error").hidden=true;$("edit-feedback").textContent="저장 중…";
  try {
    const saved=await saveEditor(status);
    const message=status==="CONFIRMED"?(saved.taxInvoice?"세금계산서":"영수증")+"를 확정했습니다. 장부와 엑셀 내보내기에 반영됩니다.":saved.duplicateState==="SUSPECTED"?"중복 의심 내역으로 저장했습니다. 원본을 비교한 뒤 판단해 주세요.":"검토 대기로 저장했습니다.";
    $("edit-feedback").textContent=message;notice(message,saved.duplicateState==="SUSPECTED");
    try{await load();}catch(error){notice("저장은 완료했지만 목록을 갱신하지 못했습니다. "+error.message,true);}
  } catch(error) { $("edit-feedback").textContent="";$("edit-error").textContent=error.message;$("edit-error").hidden=false; }
  finally {editorSaving=false;controls.forEach((node,i)=>node.disabled=previous[i]);BookkeepingUI.applyLocks();DuplicateUI.applyLocks();}
});
// 삭제는 선택 내역과 증빙 사진을 함께 없애므로 사용자 확인을 받은 뒤 요청합니다.
$("delete-button").addEventListener("click",async()=>{if(!confirm("이 영수증 내역과 사진을 삭제할까요?"))return;try { await api("/api/expenses/"+$("edit-id").value,{method:"DELETE"}); $("editor").close(); await load(); notice("영수증을 삭제했습니다."); } catch(e) { $("edit-error").textContent=e.message; $("edit-error").hidden=false; }});
$("guide-button").addEventListener("click",()=>$("guide").showModal()); $("close-guide").addEventListener("click",()=>$("guide").close());
// 구글 전송은 현재 필터가 아닌 확정된 전체 장부입니다. 전용 탭 갱신 범위를 확인한 뒤 요청합니다.
$("sync-button").addEventListener("click",async()=>{
  if(!config.sheetsConfigured) { $("guide").showModal(); return; }
  if(!confirm("확정된 전체 장부를 Google Sheets로 전송합니다. ‘영수증장부_APP’ 탭이 현재 PC 장부로 갱신됩니다. 진행할까요?")) return;
  $("sync-button").disabled=true;
  try { const result=await api("/api/sheets/sync",{method:"POST"}); notice(result.message); }
  catch(e) { notice(e.message,true); } finally { $("sync-button").disabled=false; }
});
// 처음 열 때 설정·선택 목록·연결 안내를 준비하고 장부를 조회합니다.
async function init() {
  $("filter-month").value=selectedExpenseMonth;updateExpenseScope();
  try { config=await api("/api/config"); options($("filter-category"),config.categories); options($("edit-category"),config.categories); options($("edit-paymentMethod"),config.payments);
    $("mode-label").textContent=config.aiEnabled?"로컬 AI 연결 모드 · "+config.aiModel:"무료 기본 모드 · OCR + 규칙";
    $("sheets-state").textContent=config.sheetsConfigured?"직접 연결 설정됨":"파일 가져오기"; $("sync-button").textContent=config.sheetsConfigured?"전체 확정 장부 전송 ↗":"연결 및 전송 안내 ↗";
    DocumentForms.init();InvoiceUI.init();NtsUI.init();NtsSettingsUI.init();await BookkeepingUI.init();await load();
  } catch(e) { notice("앱을 불러오지 못했습니다. "+e.message,true); }
}
init();
