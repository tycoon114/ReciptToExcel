"use strict";
window.ReceiptRegionUI=(()=>{
  const el=id=>document.getElementById(id);
  const fieldLabels={vendor:"거래처(가맹점명)",vatAmount:"부가세",supplyAmount:"공급가액",amount:"총금액",
    businessNumber:"사업자등록번호",approvalNumber:"승인번호",receiptDate:"지출일자",receiptTime:"거래 시간",vendorAddress:"거래처 주소",description:"적요"};
  let snapshot=null,selection=null,drag=null,scale=1,mode="select",busy=false,loaded=false;
  let revision=0,resultRevision=-1;
  const dialog=()=>el("receipt-region-dialog"),image=()=>el("region-image"),viewport=()=>el("region-viewport");
  function message(text,error=false){el("region-message").textContent=text;el("region-message").classList.toggle("form-error",error);}
  function current(){return snapshot&&el("editor").open&&el("edit-id").value===snapshot.id&&Number(el("edit-version").value)===snapshot.version;}
  function update(){
    const text=el("region-result").value.trim(),valid=loaded&&selection&&selection.width>=3&&selection.height>=3;
    el("region-read").disabled=busy||!valid;
    for(const id of ["region-zoom-in","region-zoom-out","region-fit","region-select","region-pan","region-clear"])el(id).disabled=busy||!loaded;
    el("region-close").disabled=busy;el("region-result").disabled=busy;
    const canApply=!busy&&current()&&!el("edit-productNames").disabled&&text&&resultRevision===revision;
    el("region-add").disabled=!canApply;el("region-replace").disabled=!canApply;el("region-copy").disabled=busy||!text;
    const ready=!busy&&current()&&text&&resultRevision===revision;
    for(const button of dialog().querySelectorAll("[data-region-field]"))button.disabled=!ready||el("edit-"+button.dataset.regionField).disabled;
    const chooser=el("region-field");
    for(const option of chooser.options)option.disabled=el("edit-"+option.value).disabled;
    chooser.disabled=busy||!current()||Array.from(chooser.options).every(option=>option.disabled);
    el("region-apply-field").disabled=!ready||chooser.disabled||el("edit-"+chooser.value).disabled;
    el("region-select").setAttribute("aria-pressed",String(mode==="select"));
    el("region-pan").setAttribute("aria-pressed",String(mode==="pan"));
    el("region-stage").dataset.mode=mode;
    el("region-selection-info").textContent=selection?`선택 영역: ${selection.width} × ${selection.height} 픽셀`:"영역 선택을 누르고 사진에서 읽을 부분을 드래그하세요.";
  }
  function paint(){
    const stage=el("region-stage"),box=el("region-selection");
    stage.style.width=(image().naturalWidth*scale)+"px";stage.style.height=(image().naturalHeight*scale)+"px";
    el("region-zoom").textContent=Math.round(scale*100)+"%";
    box.hidden=!selection;
    if(selection){
      box.style.left=(selection.x/image().naturalWidth*100)+"%";box.style.top=(selection.y/image().naturalHeight*100)+"%";
      box.style.width=(selection.width/image().naturalWidth*100)+"%";box.style.height=(selection.height/image().naturalHeight*100)+"%";
    }
  }
  function zoom(value){
    if(!loaded||busy)return;
    const view=viewport(),x=(view.scrollLeft+view.clientWidth/2)/scale,y=(view.scrollTop+view.clientHeight/2)/scale;
    scale=Math.min(4,Math.max(.01,value));paint();view.scrollLeft=x*scale-view.clientWidth/2;view.scrollTop=y*scale-view.clientHeight/2;
  }
  function fit(){if(!loaded||busy)return;scale=Math.min(1,(viewport().clientWidth-20)/image().naturalWidth,(viewport().clientHeight-20)/image().naturalHeight);scale=Math.max(.01,scale);paint();viewport().scrollTo(0,0);}
  function point(event){
    const box=image().getBoundingClientRect();
    return {x:Math.max(0,Math.min(image().naturalWidth,(event.clientX-box.left)/box.width*image().naturalWidth)),
      y:Math.max(0,Math.min(image().naturalHeight,(event.clientY-box.top)/box.height*image().naturalHeight))};
  }
  function pointerDown(event){
    if(!loaded||busy||!event.isPrimary||event.button!==0)return;
    event.preventDefault();el("region-stage").setPointerCapture(event.pointerId);
    drag={id:event.pointerId,start:point(event),clientX:event.clientX,clientY:event.clientY,left:viewport().scrollLeft,top:viewport().scrollTop};
    if(mode==="select"){revision++;selection=null;paint();message("드래그해서 영역을 지정한 뒤 선택 영역 읽기를 누르세요. 이전 결과는 새로 읽기 전까지 남습니다.");update();}
  }
  function pointerMove(event){
    if(!drag||drag.id!==event.pointerId)return;
    event.preventDefault();
    if(mode==="pan"){viewport().scrollLeft=drag.left-(event.clientX-drag.clientX);viewport().scrollTop=drag.top-(event.clientY-drag.clientY);return;}
    const end=point(event),x=Math.floor(Math.min(drag.start.x,end.x)),y=Math.floor(Math.min(drag.start.y,end.y));
    selection={x,y,width:Math.min(image().naturalWidth,Math.ceil(Math.max(drag.start.x,end.x)))-x,
      height:Math.min(image().naturalHeight,Math.ceil(Math.max(drag.start.y,end.y)))-y};paint();
  }
  function pointerUp(event){
    if(!drag||drag.id!==event.pointerId)return;
    pointerMove(event);drag=null;
    if(el("region-stage").hasPointerCapture(event.pointerId))el("region-stage").releasePointerCapture(event.pointerId);
    update();
  }
  function open(){
    if(photoBusy||editorSaving||BookkeepingUI.isBusy()||NtsUI.isBusy())return;
    if(!el("edit-id").value||el("receipt-preview").hidden||InvoiceUI.value())return;
    snapshot={id:el("edit-id").value,version:Number(el("edit-version").value)};
    selection=null;drag=null;loaded=false;busy=false;revision=0;resultRevision=-1;mode="select";
    el("region-result").value="";el("region-selection").hidden=true;
    message("원본 사진을 불러오는 중…");
    dialog().showModal();update();
    image().onload=()=>{
      if(!dialog().open)return;
      loaded=true;scale=Math.min(1,(viewport().clientWidth-20)/image().naturalWidth);scale=Math.max(.01,scale);
      paint();viewport().scrollTo(0,0);message("영역 선택으로 드래그하고, 이동 모드나 스크롤로 사진을 움직일 수 있습니다.");update();
    };
    image().onerror=()=>{loaded=false;message("원본 사진을 불러오지 못했습니다. 검토 창을 다시 열어 주세요.",true);update();};
    image().src=el("receipt-preview").src;
  }
  async function read(){
    if(busy||!loaded||!selection||selection.width<3||selection.height<3)return;
    if(!current()){message("영수증이 바뀌었습니다. 검토 창에서 다시 열어 주세요.",true);return;}
    const selectedRevision=revision;busy=true;update();message("선택 영역을 읽고 있습니다. 잠시 기다려 주세요…");
    try{
      const result=await api(`/api/expenses/${encodeURIComponent(snapshot.id)}/region-ocr`,{method:"POST",headers:{"Content-Type":"application/json"},
        body:JSON.stringify({version:snapshot.version,imageWidth:image().naturalWidth,imageHeight:image().naturalHeight,...selection})});
      if(!current()||revision!==selectedRevision)throw new Error("선택 정보가 바뀌었습니다. 다시 읽어 주세요.");
      el("region-result").value=result.text;resultRevision=revision;
      message(result.text.trim()?result.message+" 결과를 수정한 뒤 적용하세요.":"글자를 읽지 못했습니다. 영역을 넓히거나 직접 입력해 주세요.");
    }catch(error){message(error.message+" 기존 입력 내용은 변경하지 않았습니다.",true);}
    finally{busy=false;update();}
  }
  function apply(replace){
    if(busy||!current()||el("edit-productNames").disabled||resultRevision!==revision)return;
    const text=el("region-result").value.trim();if(!text)return;
    const target=el("edit-productNames"),before=target.value.trim(),next=replace||!before?text:before+"\n"+text;
    if(next.length>4000){message("구입 품명은 4,000자 이내로 입력해 주세요. 인식 결과를 줄여 주세요.",true);return;}
    setDraft(target,"구입 품명",next);
  }
  let completingAmounts=false;
  const amountIds=["edit-amount","edit-supplyAmount","edit-vatAmount"];
  function amountMessage(text,computed=false){
    const node=el("amount-completion-message");node.hidden=!text;node.textContent=text;node.dataset.computed=String(computed);
  }
  function resetAmounts(){
    for(const id of amountIds){delete el(id).dataset.amountDerivedValue;}
    amountMessage("");
  }
  function completeMissingAmount(changedId,fromRegion=false){
    if(completingAmounts||!amountIds.includes(changedId)||!el("editor").open||InvoiceUI.value()||el(changedId).disabled)return "";
    if(el(changedId).value.trim()===""&&!el(changedId).validity.badInput){amountMessage("");return "";}
    completingAmounts=true;
    try{
      const text=completeAmountValues(changedId,fromRegion);
      if(text)amountMessage(text,text.includes("차액으로 채웠습니다"));
      else if(el("amount-completion-message").dataset.computed!=="true")amountMessage("");
      return text;
    }finally{completingAmounts=false;}
  }
  function completeAmountValues(changedId,fromRegion=false){
    if(!["edit-amount","edit-supplyAmount","edit-vatAmount"].includes(changedId))return "";
    const read=id=>{
      const input=el(id),value=input.value.trim();
      if(input.validity.badInput)throw new Error("금액에 숫자 외의 글자가 있습니다. 입력을 확인해 주세요.");
      if(value==="")return null;
      if(!/^[0-9]+$/.test(value)||!input.checkValidity())throw new Error("다른 금액의 입력 형식도 확인해 주세요. 차액 보완은 하지 않았습니다.");
      const number=Number(value);
      if(!Number.isSafeInteger(number)||number<0||number>999999999999)throw new Error("다른 금액이 유효하지 않아 차액 보완하지 않았습니다.");
      return number;
    };
    // 부분 인식으로 적용한 값을 기준으로 반대쪽 기존 값은 무시하고 재계산합니다.
    const replaceSupply=fromRegion&&changedId==="edit-vatAmount",replaceVat=fromRegion&&changedId==="edit-supplyAmount";
    let total,supply,vat;
    try{total=read("edit-amount");supply=replaceSupply?null:read("edit-supplyAmount");vat=replaceVat?null:read("edit-vatAmount");}
    catch(error){return error.message;}
    if(total===null)return "총금액이 없어 나머지 금액은 계산하지 않았습니다.";
    const derived=id=>el(id).dataset.amountDerivedValue!==undefined&&el(id).dataset.amountDerivedValue===el(id).value;
    // 이번 창에서 차액으로 채운 칸만 갱신합니다. 사용자가 건드린 칸과 저장된 기존 값은 유지합니다.
    if(!replaceVat&&changedId!=="edit-supplyAmount"&&derived("edit-supplyAmount"))supply=null;
    if(!replaceSupply&&changedId!=="edit-vatAmount"&&derived("edit-vatAmount"))vat=null;
    if(supply!==null&&vat!==null)return supply+vat===total?"":"공급가액 + 부가세가 총금액과 다릅니다. 이미 입력된 값(0원 포함)은 덮어쓰지 않았으니 원본과 대조해 수정해 주세요.";
    if(supply===null&&vat===null)return "공급가액·부가세가 모두 비어 있어 세율로 추정하지 않았습니다.";
    const originalText=el("ocr-text").textContent+(dialog().open?"\n"+el("region-result").value:"");
    const separate=originalText.split(/\r?\n/).map(line=>line.replace(/\s/g,"")).filter(line=>/면세|비과세|봉사료/.test(line));
    if(separate.some(line=>!/^(?:면세(?:금액|물품)?|비과세(?:금액)?|봉사료)[:：=•·]*[₩￦]?0(?:원)?$/.test(line)))
      return "면세·비과세·봉사료가 0원이 아니거나 금액을 확인할 수 없어 차액 보완을 보류했습니다. 원본 금액 구성을 확인해 주세요.";
    const missing=supply===null?"supplyAmount":"vatAmount",known=supply===null?vat:supply;
    if(known>total)return "공급가액 또는 부가세가 총금액보다 커서 차액 보완하지 않았습니다.";
    const target=el("edit-"+missing);if(target.disabled)return "잠긴 금액은 차액 보완하지 않았습니다.";
    const value=total-known,format=n=>new Intl.NumberFormat("ko-KR").format(n);
    const label=fieldLabels[missing],knownLabel=missing==="supplyAmount"?"부가세":"공급가액";
    const previous=target.value;
    const replacement=replaceSupply||replaceVat?` · 변경 전 ${label}: ${previous.trim()||"빈칸"}`:"";
    const trace=`[영역 OCR 차액 보완 기록] ${label} ${format(value)}원 = 총금액 ${format(total)}원 - ${knownLabel} ${format(known)}원 (계산값 · 원본 확인 필요)${replacement}`;
    const note=el("edit-note"),oldNote=note.value.trim(),nextNote=oldNote.split("\n").includes(trace)?oldNote:oldNote+(oldNote?"\n":"")+trace;
    if(note.disabled||nextNote.length>1000)return "계산 근거를 남길 비고 공간이 없어 차액 보완하지 않았습니다. 비고를 정리하거나 직접 입력해 주세요.";
    target.value=String(value);
    if(!target.checkValidity()){target.value=previous;return "계산 결과가 입력 범위와 맞지 않아 차액 보완하지 않았습니다.";}
    target.dataset.amountDerivedValue=target.value;
    note.value=nextNote;
    for(const input of [target,note]){
      input.dispatchEvent(new Event("input",{bubbles:true}));input.dispatchEvent(new Event("change",{bubbles:true}));
    }
    return `${label} ${format(value)}원을 총금액과의 차액으로 채웠습니다. 계산 근거는 비고에 남겼습니다.`;
  }
  function setDraft(target,label,value){
    if(target.maxLength>0&&value.length>target.maxLength){message(`${label}은 ${target.maxLength}자 이내로 수정해 주세요.`,true);return;}
    const previous=target.value;target.value=value;
    if(!target.checkValidity()){target.value=previous;message(`${label} 입력 형식에 맞게 인식 결과를 수정해 주세요.`,true);return;}
    if(amountIds.includes(target.id))delete target.dataset.amountDerivedValue;
    const completion=completeMissingAmount(target.id,true);
    target.dispatchEvent(new Event("input",{bubbles:true}));target.dispatchEvent(new Event("change",{bubbles:true}));
    dialog().close();target.focus();el("edit-feedback").textContent=`${label} 입력칸에 반영했습니다. ${completion} 아직 저장하지 않았습니다. 기존 저장 버튼을 눌러 주세요.`;
  }
  function cleanField(field,raw){
    let text=raw.normalize("NFKC").replace(/\s+/g," ").trim();
    if(!text)throw new Error("적용할 글자가 없습니다.");
    if(["amount","supplyAmount","vatAmount"].includes(field)){
      const labels={amount:/^(?:총\s*금\s*액|합\s*계(?:\s*금\s*액)?|결\s*제\s*금\s*액|카\s*드\s*매\s*출|금\s*액)\s*[:：=•·]?\s*/i,
        supplyAmount:/^(?:공\s*급\s*가(?:\s*액)?|과\s*세\s*금\s*액)\s*[:：=•·]?\s*/i,
        vatAmount:/^(?:부\s*가\s*세|세\s*액|VAT)\s*[:：=•·]?\s*/i};
      text=text.replace(labels[field],"").replace(/^(?:KRW\s*|[₩￦]\s*)/i,"").replace(/\s*(?:원|KRW)$/i,"").trim();
      if(!/^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)$/.test(text))throw new Error("금액은 하나만 남겨 주세요. 예: 5,545 또는 5545. 여러 금액·소수·음수는 그대로 적용하지 않습니다.");
      const value=Number(text.replaceAll(",",""));
      if(!Number.isSafeInteger(value)||value<0||value>999999999999)throw new Error("금액은 0~999,999,999,999원 범위의 정수로 입력해 주세요.");
      return String(value);
    }
    if(field==="businessNumber"){
      text=text.replace(/^(?:사\s*업\s*자\s*(?:등\s*록\s*)?번\s*호|등\s*록\s*번\s*호)\s*[:：=]?\s*/,"").replace(/\s+/g,"");
      if(!/^[0-9]{3}-?[0-9]{2}-?[0-9]{5}$/.test(text))throw new Error("사업자등록번호 하나만 남겨 주세요. 예: 000-00-00000");
      const digits=text.replaceAll("-","");
      const weights=[1,3,7,1,3,7,1,3,5];let sum=0;
      for(let i=0;i<weights.length;i++)sum+=Number(digits[i])*weights[i];
      sum+=Math.floor(Number(digits[8])*5/10);
      if(/^([0-9])\1{9}$/.test(digits)||(10-sum%10)%10!==Number(digits[9]))throw new Error("사업자등록번호 검증번호가 맞지 않습니다. 원본과 대조해 수정해 주세요.");
      return digits.slice(0,3)+"-"+digits.slice(3,5)+"-"+digits.slice(5);
    }
    if(field==="approvalNumber"){
      text=text.replace(/^승\s*인\s*번\s*호\s*[:：=]?\s*/,"");
      if(!/^[A-Za-z0-9-]{1,40}$/.test(text))throw new Error("승인번호 하나만 남겨 주세요. 영문·숫자·하이픈만 사용할 수 있습니다.");
      return text;
    }
    if(field==="receiptDate"||field==="receiptTime"){
      text=text.replace(/^(?:지\s*출\s*일\s*자|거\s*래\s*일\s*자|거\s*래\s*시\s*간|승\s*인\s*일\s*시|판\s*매\s*시\s*간|결\s*제\s*일\s*시)\s*[:：=]?\s*/,"");
      if(field==="receiptDate"){
        const match=text.match(/^([0-9]{4})\s*[-./년]\s*([0-9]{1,2})\s*[-./월]\s*([0-9]{1,2})일?(?:\s+[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?)?$/)
          ||text.match(/^([0-9]{4})([0-9]{2})([0-9]{2})(?:\s+[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?)?$/);
        if(!match)throw new Error("날짜 하나를 연도 네 자리로 입력해 주세요. 예: 2026-12-11");
        const year=Number(match[1]),month=Number(match[2]),day=Number(match[3]),date=new Date(0);
        date.setUTCFullYear(year,month-1,day);
        if(year<1||year>9999||date.getUTCFullYear()!==year||date.getUTCMonth()!==month-1||date.getUTCDate()!==day)throw new Error("실제 존재하는 날짜로 수정해 주세요.");
        return String(year).padStart(4,"0")+"-"+String(month).padStart(2,"0")+"-"+String(day).padStart(2,"0");
      }
      const match=text.match(/^(?:[0-9]{4}[-./][0-9]{1,2}[-./][0-9]{1,2}\s+)?([0-9]{1,2}):([0-9]{2})(?::([0-9]{2}))?$/);
      if(!match||Number(match[1])>23||Number(match[2])>59||(match[3]!==undefined&&Number(match[3])>59))throw new Error("시간 하나를 입력해 주세요. 예: 12:30 또는 12:30:15");
      return match[1].padStart(2,"0")+":"+match[2]+(match[3]===undefined?"":":"+match[3]);
    }
    if(field==="vendor")text=text.replace(/^(?:가\s*맹\s*점\s*명|거\s*래\s*처|상\s*호)(?:\s*[:：]\s*|\s+)/,"");
    if(field==="vendorAddress")text=text.replace(/^(?:가\s*맹\s*점\s*주\s*소|매\s*장\s*주\s*소|주\s*소)\s*[:：]\s*/,"");
    if(field==="description")text=text.replace(/^적\s*요\s*[:：]\s*/,"");
    if(!text.trim())throw new Error("적용할 글자를 확인해 주세요.");
    return text.trim();
  }
  function applyField(field){
    if(!Object.hasOwn(fieldLabels,field)||busy||!current()||resultRevision!==revision)return;
    const target=el("edit-"+field);if(target.disabled)return;
    try{setDraft(target,fieldLabels[field],cleanField(field,el("region-result").value));}
    catch(error){message(error.message,true);}
  }
  async function copy(){
    const text=el("region-result").value;if(busy||!text.trim())return;
    try{
      if(navigator.clipboard?.writeText)await navigator.clipboard.writeText(text);
      else{el("region-result").focus();el("region-result").select();if(!document.execCommand("copy"))throw new Error("copy failed");}
      message("인식 결과를 복사했습니다. 원하시는 입력칸에 붙여넣으세요.");
    }catch(error){el("region-result").focus();el("region-result").select();message("자동 복사가 되지 않았습니다. 선택된 결과를 Ctrl+C로 복사해 주세요.",true);}
  }
  document.addEventListener("DOMContentLoaded",()=>{
    el("receipt-region-open").addEventListener("click",open);
    el("region-close").addEventListener("click",()=>{if(!busy)dialog().close();});
    dialog().addEventListener("cancel",event=>{if(busy)event.preventDefault();});
    dialog().addEventListener("close",()=>{drag=null;});
    el("region-stage").addEventListener("pointerdown",pointerDown);el("region-stage").addEventListener("pointermove",pointerMove);
    el("region-stage").addEventListener("pointerup",pointerUp);el("region-stage").addEventListener("pointercancel",()=>{drag=null;update();});
    for(const [id,value]of [["region-select","select"],["region-pan","pan"]])el(id).addEventListener("click",()=>{mode=value;update();});
    el("region-zoom-in").addEventListener("click",()=>zoom(scale*1.25));el("region-zoom-out").addEventListener("click",()=>zoom(scale/1.25));
    el("region-fit").addEventListener("click",fit);el("region-clear").addEventListener("click",()=>{selection=null;revision++;paint();update();});
    el("region-read").addEventListener("click",read);el("region-result").addEventListener("input",update);
    el("region-add").addEventListener("click",()=>apply(false));el("region-replace").addEventListener("click",()=>apply(true));
    el("region-copy").addEventListener("click",copy);
    for(const id of amountIds){
      const input=el(id);
      input.addEventListener("input",event=>{if(event.isTrusted)delete input.dataset.amountDerivedValue;});
      input.addEventListener("change",()=>completeMissingAmount(id));
      input.addEventListener("paste",event=>{
        if(input.disabled||InvoiceUI.value())return;
        const text=event.clipboardData?.getData("text");if(!text?.trim())return;
        event.preventDefault();
        try{
          const value=cleanField(id.slice(5),text),before=input.value;input.value=value;
          if(!input.checkValidity()){input.value=before;throw new Error("금액 입력 범위와 형식을 확인해 주세요.");}
          delete input.dataset.amountDerivedValue;
          input.dispatchEvent(new Event("input",{bubbles:true}));input.dispatchEvent(new Event("change",{bubbles:true}));
        }catch(error){amountMessage(error.message);}
      });
    }
    for(const button of dialog().querySelectorAll("[data-region-field]"))button.addEventListener("click",()=>applyField(button.dataset.regionField));
    el("region-field").addEventListener("change",update);
    el("region-apply-field").addEventListener("click",()=>applyField(el("region-field").value));
  });
  return {open,resetAmounts};
})();
