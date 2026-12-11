"use strict";
window.ImportHome=(()=>{
  const labels={CARD_PDF:"법인카드 내역",ACCOUNT_PDF:"계좌 입출금 내역",TAX_INVOICE:"세금계산서",RECEIPT_PHOTO:"영수증 사진"};
  const el=id=>document.getElementById(id);
  let entries=[],busy=false,receiptBusy=false,loadRevision=0;
  let analyses=new Map(),analysisDocuments=[];
  const currencyDrafts=new Map();
  let duplicateNotices=[],highlightedId="",highlightTimer,duplicateViewRevision=0;
  const states={PENDING:"분석 대기",READY:"추출 완료",REVIEW:"원본 확인 필요",FAILED:"분석 실패",PHOTO_PENDING:"사진 처리 대기"};
  function message(text,error=false){el("import-status").textContent=text;el("import-status").hidden=false;el("import-status").classList.toggle("error",error);}
  function showView(view){
    // 화면 표시만 전환하며 자료 가져오기·월별 기능과 데이터는 그대로 유지합니다.
    if(document.body.dataset.importWorkspacesHidden==="true"&&view!=="legacy")view="legacy";
    const sections={imports:"import-home",monthly:"monthly-results",legacy:"legacy-workspace"};
    const buttons={imports:["imports-nav","mobile-imports"],monthly:["monthly-nav","mobile-monthly"],legacy:["legacy-nav","mobile-legacy"]};
    for(const [name,id] of Object.entries(sections)){
      const active=name===view;
      el(id).hidden=!active;
      for(const buttonId of buttons[name]){
        const button=el(buttonId);
        button.classList.toggle("nav-active",active);
        if(active)button.setAttribute("aria-current","page");
        else button.removeAttribute("aria-current");
      }
    }
    document.title={imports:"자료 가져오기",monthly:"월별 결과",legacy:"경비 지출장부"}[view]+" | ReceiptToExcel";
    window.scrollTo(0,0);
    window.dispatchEvent(new CustomEvent("workspace-view",{detail:view}));
  }
  function showTab(name){
    if(!el("import-panel-"+name))return;
    for(const button of document.querySelectorAll("[data-import-tab]")){
      const active=button.dataset.importTab===name;
      button.setAttribute("aria-selected",String(active));button.tabIndex=active?0:-1;
      el("import-panel-"+button.dataset.importTab).hidden=!active;
    }
  }
  function render(){
    const blocked=busy||receiptBusy;
    const body=el("import-rows");body.replaceChildren();
    const selected=el("import-kind-filter").value;
    const documentsById=new Map(analysisDocuments.map(doc=>[doc.file.id,doc]));
    const visible=entries.filter(entry=>!selected || entry.kind===selected);
    for(const entry of visible){
      const row=document.createElement("tr");
      row.dataset.importId=entry.id;row.tabIndex=-1;
      row.classList.toggle("import-row-highlight",entry.id===highlightedId);
      for(const text of [entry.name,labels[entry.kind],entry.pages?entry.pages+"쪽":Math.ceil(entry.size/1024)+" KB",
        new Date(entry.uploadedAt).toLocaleString("ko-KR"),status(entry)]){
        const cell=document.createElement("td");cell.textContent=text;row.append(cell);
      }
      const currencyCell=document.createElement("td"),setting=documentsById.get(entry.id)?.currencySetting;
      if(analyzable(entry)){
        const select=document.createElement("select");select.setAttribute("aria-label",entry.name+" 통화 지정");
        for(const [value,label]of [["","원본 통화 사용"],["KRW","KRW(원화)"]]){
          const option=document.createElement("option");option.value=value;option.textContent=label;select.append(option);
        }
        select.value=currencyDrafts.get(entry.id)??setting?.currency??"";select.disabled=blocked;
        const save=document.createElement("button");save.type="button";save.className="button";save.textContent="저장";
        save.disabled=blocked||select.value===(setting?.currency||"");select.addEventListener("change",()=>{
          if(select.value===(setting?.currency||""))currencyDrafts.delete(entry.id);else currencyDrafts.set(entry.id,select.value);
          save.disabled=blocked||select.value===(setting?.currency||"");
        });
        save.addEventListener("click",()=>saveCurrency(entry,select.value,setting?.revision||"").catch(error=>message(error.message,true)));
        currencyCell.className="import-currency";currencyCell.append(select,save);
        if(setting?.currency){const note=document.createElement("small");note.textContent="KRW · 사용자 확인";currencyCell.append(note);}
      }else currencyCell.textContent="—";
      row.append(currencyCell);
      const cell=document.createElement("td"),link=document.createElement("a");
      link.textContent="원본 받기";link.className="text-button";link.href="/api/imports/"+encodeURIComponent(entry.id)+"/original";
      const remove=document.createElement("button");
      remove.type="button";remove.className="text-button import-delete";remove.textContent="삭제";
      remove.disabled=blocked;remove.setAttribute("aria-label",entry.name+" 삭제");
      remove.addEventListener("click",()=>removeEntry(entry).catch(error=>message(error.message,true)));
      cell.className="import-file-actions";cell.append(link,remove);row.append(cell);body.append(row);
    }
    el("import-empty").hidden=visible.length>0;
    el("import-empty").textContent=selected?"이 종류로 등록한 자료가 없습니다.":"위에서 자료를 선택해 등록해 주세요.";
    el("import-count").textContent=visible.length+"개";
    renderDuplicateNotices();
    el("import-analyze").disabled=blocked || !entries.some(entry=>analyzable(entry)||entry.kind==="RECEIPT_PHOTO");
    el("import-vat-review").disabled=blocked || !entries.some(entry=>entry.kind==="CARD_PDF" && analyses.get(entry.id)?.rows.length);
  }
  async function saveCurrency(entry,currency,expectedRevision){
    if(busy||receiptBusy)return;
    lock(true);
    try{
      const documents=await api("/api/imports/file-currency",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({documentId:entry.id,currency,expectedRevision})});
      currencyDrafts.delete(entry.id);
      window.dispatchEvent(new CustomEvent("file-currency-changed",{detail:documents}));
      message(entry.name+": 통화 지정을 저장했습니다. 화면과 부가세 검토를 갱신했으며 엑셀은 다시 만들어 주세요.");
    }finally{lock(false);}
  }
  function renderDuplicateNotices(){
    const section=el("import-duplicates"),body=el("import-duplicate-items");
    section.hidden=duplicateNotices.length===0;body.replaceChildren();
    const summary=`이미 등록된 파일 ${duplicateNotices.length}개는 추가하지 않았습니다. 기존 자료는 그대로 유지됩니다.`;
    if(el("import-duplicate-summary").textContent!==summary)el("import-duplicate-summary").textContent=summary;
    for(const notice of duplicateNotices)body.append(duplicateNoticeItem(notice));
  }
  function duplicateNoticeItem(notice,inDialog=false){
      const article=document.createElement("article");article.className="import-duplicate-item";
      const heading=document.createElement("h3");heading.textContent="올린 파일: "+notice.name;article.append(heading);
      const existing=notice.existing;
      if(existing){
        const details=document.createElement("dl");
        const date=new Date(existing.uploadedAt);
        for(const [title,value] of [["기존 파일",existing.name],["자료 종류",labels[existing.kind] || existing.kind],
          ["등록일",Number.isNaN(date.getTime())?"확인되지 않음":date.toLocaleString("ko-KR")]]){
          const dt=document.createElement("dt"),dd=document.createElement("dd");dt.textContent=title;dd.textContent=value;details.append(dt,dd);
        }
        article.append(details);
        const available=entries.some(entry=>entry.id===existing.id);
        const button=document.createElement("button");button.type="button";button.className="button";
        button.textContent="기존 자료 보기";button.disabled=busy || !available;
        button.setAttribute("aria-label",existing.name+" 기존 자료 보기");
        button.addEventListener("click",()=>{
          if(inDialog)el("import-duplicate-dialog").close();
          showExisting(existing.id).catch(error=>message("기존 자료를 찾지 못했습니다. "+error.message,true));
        });
        article.append(button);
        if(!available){const help=document.createElement("p");help.textContent="현재 등록 목록에 없는 자료입니다. 삭제했거나 다른 창에서 변경했을 수 있습니다.";article.append(help);}
      }else{const help=document.createElement("p");help.textContent=notice.message;article.append(help);}
      return article;
  }
  function showDuplicateDialog(saved,failed){
    if(!duplicateNotices.length)return;
    const dialog=el("import-duplicate-dialog"),body=el("import-duplicate-dialog-items");body.replaceChildren();
    el("import-duplicate-dialog-summary").textContent=`신규 등록 ${saved}개 · 중복으로 건너뜀 ${duplicateNotices.length}개 · 등록 실패 ${failed}개`;
    for(const notice of duplicateNotices)body.append(duplicateNoticeItem(notice,true));
    if(!dialog.open)dialog.showModal();
    el("import-duplicate-dialog-title").focus();
  }
  async function showExisting(id){
    if(busy)return;
    const current=++duplicateViewRevision;
    await refresh();
    if(current!==duplicateViewRevision || busy)return;
    const existing=entries.find(entry=>entry.id===id);
    if(!existing){message("기존 자료가 현재 등록 목록에 없습니다. 삭제되었는지 확인해 주세요.",true);return;}
    if(el("import-home").hidden)showView("imports");
    showTab("files");
    el("import-kind-filter").value=existing.kind;
    clearTimeout(highlightTimer);highlightedId=id;render();
    const row=Array.from(el("import-rows").rows).find(item=>item.dataset.importId===id);
    if(!row)return;
    const reduced=window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    row.scrollIntoView({behavior:reduced?"auto":"smooth",block:"center",inline:"nearest"});row.focus({preventScroll:true});
    highlightTimer=setTimeout(()=>{
      if(highlightedId!==id)return;
      highlightedId="";
      for(const item of el("import-rows").rows)if(item.dataset.importId===id)item.classList.remove("import-row-highlight");
    },8000);
  }
  function analyzable(entry){return entry.kind!=="RECEIPT_PHOTO" && ["application/pdf","application/vnd.ms-excel","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"].includes(entry.mediaType);}
  function status(entry){
    if(entry.kind==="RECEIPT_PHOTO")return window.ReceiptLinks?.fileStatus(entry.id)||"사진·PDF 읽기 대기";
    const result=analyses.get(entry.id);
    if(!result)return analyzable(entry)?"분석 대기":"사진 처리 대기";
    return states[result.status]+(result.analyzedAt?" · "+result.rows.length+"건":"");
  }
  async function refresh(){
    const current=++loadRevision;
    const [files,documents]=await Promise.all([api("/api/imports"),api("/api/imports/analysis")]);
    if(current!==loadRevision)return;
    entries=files;analysisDocuments=documents;analyses=new Map(documents.map(document=>[document.file.id,document.analysis]));render();
    window.dispatchEvent(new CustomEvent("imports-analysis-changed",{detail:documents}));
    window.dispatchEvent(new Event("imports-changed"));
    return documents;
  }
  async function removeEntry(entry){
    if(busy)return;
    if(!window.confirm(entry.name+"\n\n이 자료의 원본과 분석·조회 결과를 삭제합니다. 모든 해당 월의 결과와 앞으로 생성하는 엑셀에서도 제외됩니다. 삭제할까요?"))return;
    lock(true);
    try{
      await api("/api/imports/"+encodeURIComponent(entry.id),{method:"DELETE"});
      ++loadRevision;
      entries=entries.filter(file=>file.id!==entry.id);analyses.delete(entry.id);render();
      window.dispatchEvent(new CustomEvent("imports-changed",{detail:{deletedId:entry.id}}));
      message(entry.name+" 자료를 삭제했습니다. 월별 결과에도 반영됩니다. 기존에 내려받은 엑셀은 다시 생성해 주세요.");
      try{await refresh();}catch(error){message("자료는 삭제했지만 목록 갱신에 실패했습니다. 새로고침해 주세요. "+error.message,true);}
    }finally{lock(false);}
  }
  function lock(value){
    busy=value;
    window.dispatchEvent(new CustomEvent("imports-busy",{detail:value||receiptBusy}));
    value=value||receiptBusy;
    document.querySelectorAll("[data-import-kind]").forEach(input=>input.disabled=value);
    document.querySelectorAll(".import-card").forEach(card=>card.setAttribute("aria-busy",String(value)));
    el("invoice-import-direction").disabled=value;
    el("import-vat-mode").disabled=value;
    el("import-refresh").disabled=value;
    render();
  }
  async function analyze(){
    if(busy)return;
    const documents=entries.filter(analyzable);
    lock(true);let ready=0;const errors=[];
    el("import-analyze").textContent="분석 중…";
    try{
      for(let i=0;i<documents.length;i++){
        const file=documents[i];message(`${i+1}/${documents.length} · ${file.name} 분석 중…`);
        try{
          const result=await api("/api/imports/"+encodeURIComponent(file.id)+"/analyze",{method:"POST"});
          analyses.set(file.id,result);render();
          if(result.status==="READY")ready++;
          else errors.push(file.name+" · "+result.issues.map(issue=>(issue.sheet?issue.sheet+" · ":issue.page?issue.page+"쪽 · ":"")+issue.message).join(" / "));
        }catch(error){errors.push(file.name+" · "+error.message);}
      }
      message(`분석 완료 ${ready}/${documents.length}개. 월별 결과에서 엑셀을 만들 수 있습니다.`+(errors.length?"\n"+errors.join("\n"):""),errors.length>0);
      const refreshed=await refresh();
      await ReceiptLinks.analyzePending();
      if(refreshed)TransactionDuplicates.showAnalysisNotice(refreshed);
    }finally{lock(false);el("import-analyze").textContent="등록 자료 분석";}
  }
  async function reviewCardVat(){
    if(busy)return;
    const mode=el("import-vat-mode").value;
    lock(true);
    message(mode==="TEST"?"테스트 조회로 카드 부가세 검토 중…":"국세청 과세유형 조회 및 카드 부가세 검토 중…");
    try{
      await api("/api/imports/card-vat?mode="+encodeURIComponent(mode),{method:"POST"});
      message((mode==="TEST"?"테스트 조회":"국세청 실제 조회")+" 검토가 끝났습니다. 월별 결과와 통합내역 엑셀에서 확인하세요.");
    }finally{try{await refresh();}finally{lock(false);}}
  }
  async function upload(input,selectedFiles=Array.from(input.files)){
    if(busy || !selectedFiles.length)return;
    duplicateNotices=[];highlightedId="";clearTimeout(highlightTimer);++duplicateViewRevision;++loadRevision;
    lock(true);
    const files=Array.from(selectedFiles),kind=input.dataset.importKind;
    const direction=kind==="TAX_INVOICE"?el("invoice-import-direction").value:"";
    const inputs=Array.from(document.querySelectorAll("[data-import-kind]"));
    inputs.forEach(node=>node.disabled=true);
    let saved=0;const errors=[],duplicates=[];
    try{
      for(let i=0;i<files.length;i++){
        const file=files[i],limit=kind==="RECEIPT_PHOTO"&&!file.name.toLowerCase().endsWith(".pdf")?10:25;
        message(`${i+1}/${files.length} · ${file.name} 등록 중…`);
        const extension=file.name.split(".").pop().toLowerCase();
        const allowed=kind==="RECEIPT_PHOTO"?["jpg","jpeg","png","pdf"]:kind==="TAX_INVOICE"?["pdf","xlsx","xls","jpg","jpeg","png"]:["pdf","xlsx","xls"];
        if(!allowed.includes(extension)){errors.push(file.name+" · 이 자료 종류에서 지원하지 않는 파일 형식입니다.");continue;}
        if(file.size>limit*1024*1024){errors.push(file.name+` · ${limit}MB를 초과했습니다.`);continue;}
        const data=new FormData();data.append("kind",kind);data.append("file",file);
        data.append("invoiceDirection",direction);
        try{const entry=await api("/api/imports",{method:"POST",body:data});entries.unshift(entry);saved++;render();}
        catch(error){
          if(error.code==="DUPLICATE_IMPORT"){
            duplicates.push(file.name+" · "+error.message);
            duplicateNotices.push({name:file.name,existing:error.existingFile,message:error.message});
            if(error.existingFile && !entries.some(entry=>entry.id===error.existingFile.id))entries.unshift(error.existingFile);
            render();
          }else errors.push(file.name+" · "+error.message);
        }
      }
      message(`${labels[kind]} ${saved}개 등록 · 중복으로 건너뜀 ${duplicates.length}개`+
        (duplicates.length?"\n아래 중복 안내에서 기존 자료를 확인하세요.":"")+(errors.length?"\n"+errors.join("\n"):""),errors.length>0);
    }finally{
      lock(false);input.value="";
      window.dispatchEvent(new Event("imports-changed"));
      showDuplicateDialog(saved,errors.length);
    }
  }
  function fileDrag(event){return Array.from(event.dataTransfer?.types || []).includes("Files");}
  function bindDrop(input){
    const card=input.closest(".import-card");
    let depth=0;
    card.addEventListener("dragenter",event=>{
      if(!fileDrag(event))return;
      event.preventDefault();depth++;
      card.classList.toggle("import-dragging",!busy);
    });
    card.addEventListener("dragover",event=>{
      if(!fileDrag(event))return;
      event.preventDefault();event.dataTransfer.dropEffect=busy?"none":"copy";
    });
    card.addEventListener("dragleave",()=>{
      depth=Math.max(0,depth-1);
      if(!depth)card.classList.remove("import-dragging");
    });
    card.addEventListener("drop",event=>{
      if(!fileDrag(event))return;
      event.preventDefault();event.stopPropagation();depth=0;card.classList.remove("import-dragging");
      if(busy){message("자료 처리 중입니다. 현재 작업이 끝난 뒤 파일을 놓아 주세요.",true);return;}
      const files=Array.from(event.dataTransfer.files);
      if(!files.length){message("등록할 파일을 선택해 자료 카드에 놓아 주세요.",true);return;}
      upload(input,files).catch(error=>message(error.message,true));
    });
  }
  function init(){
    const tabs=Array.from(document.querySelectorAll("[data-import-tab]"));
    tabs.forEach((button,index)=>{
      button.addEventListener("click",()=>showTab(button.dataset.importTab));
      button.addEventListener("keydown",event=>{
        let next=index;
        if(event.key==="ArrowRight")next=(index+1)%tabs.length;
        else if(event.key==="ArrowLeft")next=(index+tabs.length-1)%tabs.length;
        else if(event.key==="Home")next=0;
        else if(event.key==="End")next=tabs.length-1;
        else return;
        event.preventDefault();showTab(tabs[next].dataset.importTab);tabs[next].focus();
      });
    });
    window.addEventListener("receipt-links-busy",event=>{receiptBusy=event.detail;lock(busy);});
    window.addEventListener("receipt-links-updated",render);
    for(const name of ["transaction-duplicates-changed","annotations-saved","card-cancellations-changed","vat-duplicates-changed","file-currency-changed"])
      window.addEventListener(name,event=>{
        ++loadRevision;analysisDocuments=event.detail;analyses=new Map(event.detail.map(doc=>[doc.file.id,doc.analysis]));render();
        window.dispatchEvent(new CustomEvent("imports-analysis-changed",{detail:analysisDocuments}));
      });
    document.querySelectorAll("[data-close-duplicate-dialog]").forEach(button=>
      button.addEventListener("click",()=>el("import-duplicate-dialog").close()));
    el("import-duplicate-dialog").addEventListener("click",event=>{
      if(event.target!==el("import-duplicate-dialog"))return;
      const box=event.target.getBoundingClientRect();
      if(event.clientX<box.left || event.clientX>box.right || event.clientY<box.top || event.clientY>box.bottom)event.target.close();
    });
    el("monthly-nav").addEventListener("click",()=>showView("monthly"));
    el("mobile-monthly").addEventListener("click",()=>showView("monthly"));
    el("mobile-imports").addEventListener("click",()=>showView("imports"));
    el("imports-nav").addEventListener("click",()=>showView("imports"));
    el("legacy-nav").addEventListener("click",()=>showView("legacy"));
    el("mobile-legacy").addEventListener("click",()=>showView("legacy"));
    el("legacy-back").addEventListener("click",()=>showView("imports"));
    el("import-refresh").addEventListener("click",()=>refresh().catch(error=>message(error.message,true)));
    el("import-analyze").addEventListener("click",()=>analyze().catch(error=>message(error.message,true)));
    el("import-vat-review").addEventListener("click",()=>reviewCardVat().catch(error=>message(error.message,true)));
    el("import-kind-filter").addEventListener("change",render);
    document.querySelectorAll("[data-import-kind]").forEach(input=>{
      input.addEventListener("change",()=>upload(input).catch(error=>message(error.message,true)));
      bindDrop(input);
    });
    document.addEventListener("dragover",event=>{if(fileDrag(event))event.preventDefault();});
    document.addEventListener("drop",event=>{
      if(!fileDrag(event))return;
      event.preventDefault();
      if(!el("import-home").hidden && !event.target.closest?.(".import-card"))message("자료 종류에 맞는 카드 안에 파일을 놓아 주세요.",true);
    });
    showView(document.body.dataset.importWorkspacesHidden==="true"?"legacy":"imports");
    window.addEventListener("workspace-view",event=>{
      if(event.detail==="imports")refresh().catch(error=>message("자료 목록을 불러오지 못했습니다. "+error.message,true));
    });
    refresh().catch(error=>message("자료 목록을 불러오지 못했습니다. "+error.message,true));
  }
  return {init,showView,showTab,getDocuments:()=>analysisDocuments};
})();
ImportHome.init();
