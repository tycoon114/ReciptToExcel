// Local OCR experiments: installed Python and model paths, no downloads or installation.
window.OcrSettingsUI=(()=>{
  const el=id=>document.getElementById(id);
  let busy=false,bundled=false;
  function message(text,error=false){el('ocr-settings-message').textContent=text;el('ocr-settings-message').classList.toggle('form-error',error);}
  function fields(){return {engine:el('ocr-engine').value,detector:el('ocr-detector').value,python:el('ocr-python').value.trim(),cache:el('ocr-cache').value.trim()};}
  function toggle(){el('ocr-paddle-fields').hidden=el('ocr-engine').value!=='PADDLE';el('ocr-test').disabled=busy||el('ocr-engine').value!=='PADDLE';}
  function lock(value){busy=value;el('ocr-settings-form').querySelectorAll('button,input,select').forEach(x=>x.disabled=value);if(bundled){el('ocr-detector').querySelector('[value=PP-OCRv5_server_det]').disabled=true;el('ocr-python').disabled=true;el('ocr-cache').disabled=true;}toggle();}
  async function open(){
    if(busy)return;
    message('설정을 불러오는 중…');el('ocr-settings').showModal();lock(true);
    try{
      const s=await api('/api/ocr-settings');
      bundled=!!s.bundled;el('ocr-python').closest('details').hidden=bundled;
      el('ocr-engine').value=s.engine;el('ocr-detector').value=s.detector;el('ocr-python').value=s.python;el('ocr-cache').value=s.cache;
      message(s.bundleMessage||'선택한 OCR은 다음 영수증 분석부터 적용됩니다. 기존 분석 결과는 유지됩니다.');
    }catch(e){message(e.message,true);}finally{lock(false);}
  }
  async function submit(test){
    if(busy)return;
    const value=fields();lock(true);message(test?'Paddle 모델을 불러오는 중… 첫 실행은 시간이 걸릴 수 있습니다.':'OCR 설정 저장 중…');
    try{
      const result=await api('/api/ocr-settings'+(test?'/test':''),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(value)});
      message(test?result.message:'저장했습니다. 다음 분석부터 '+(result.engine==='PADDLE'?'PaddleOCR':'Windows OCR')+'을 사용합니다. 기존 영수증은 다시 읽어야 결과가 바뀝니다.');
    }catch(e){message(e.message,true);}finally{lock(false);}
  }
  document.addEventListener('DOMContentLoaded',()=>{
    el('ocr-settings-button').addEventListener('click',open);
    el('ocr-engine').addEventListener('change',toggle);
    el('close-ocr-settings').addEventListener('click',()=>el('ocr-settings').close());
    el('ocr-settings').addEventListener('cancel',e=>{if(busy)e.preventDefault();});
    el('ocr-settings-form').addEventListener('submit',e=>{e.preventDefault();submit(false);});
    el('ocr-test').addEventListener('click',()=>submit(true));
  });
  return {open};
})();
