"""Local JSON-lines OCR worker. Existing local models only; no installation/download."""
import argparse
import json
import os
from pathlib import Path
import sys
import traceback

# Keep the protocol on its own descriptor; Python and native inference logs go to stderr.
protocol = os.fdopen(os.dup(sys.stdout.fileno()), 'w', encoding='utf-8', buffering=1)
os.dup2(sys.stderr.fileno(), sys.stdout.fileno())

def reply(value):
    protocol.write('RECEIPT_OCR:' + json.dumps(value, ensure_ascii=False) + '\n')
    protocol.flush()

def arrange(texts, polygons, scores):
    if not len(texts) == len(polygons) == len(scores):
        raise ValueError('OCR text/coordinate counts differ')
    words=[]
    for text,points,score in zip(texts,polygons,scores):
        if not str(text).strip():continue
        xs=[float(p[0]) for p in points];ys=[float(p[1]) for p in points]
        words.append(dict(text=str(text),left=min(xs),right=max(xs),top=min(ys),bottom=max(ys),confidence=float(score)))
    words.sort(key=lambda w:((w['top']+w['bottom'])/2,w['left']))
    groups=[]
    for word in words:
        if groups:
            group=groups[-1]
            center=sum((w['top']+w['bottom'])/2 for w in group)/len(group)
            height=sum(w['bottom']-w['top'] for w in group)/len(group)
            if abs((word['top']+word['bottom'])/2-center)<=max(6,height*.55):
                group.append(word);continue
        groups.append([word])
    rows=[]
    for group in groups:
        group.sort(key=lambda w:w['left'])
        rows.append(dict(text=' '.join(w['text'] for w in group),top=min(w['top'] for w in group),bottom=max(w['bottom'] for w in group),words=group))
    return rows

def main():
    parser=argparse.ArgumentParser();parser.add_argument('--cache',required=True);parser.add_argument('--detector',required=True);args=parser.parse_args()
    cache=Path(args.cache)
    models=cache/'official_models'
    detector=models/args.detector;recognizer=models/'korean_PP-OCRv5_mobile_rec'
    os.environ['PADDLE_PDX_CACHE_HOME']=str(cache)
    # PaddleX 3.3 uses the prefixed flag; keep the old alias for compatible releases.
    os.environ['PADDLE_PDX_DISABLE_MODEL_SOURCE_CHECK']='True'
    os.environ['DISABLE_MODEL_SOURCE_CHECK']='True'
    engine=None
    for line in sys.stdin:
        try:
            request=json.loads(line)
            if request.get('action') not in ('check','read'):raise ValueError('Unknown worker action')
            if engine is None:
                for model in (detector,recognizer):
                    for filename in ('inference.json','inference.pdiparams','inference.yml'):
                        part=model/filename
                        if not part.is_file() or part.stat().st_size==0:raise ValueError('Local model missing: '+str(part))
                from paddleocr import PaddleOCR
                import paddle
                engine=PaddleOCR(text_detection_model_name=args.detector,text_detection_model_dir=str(detector),
                    text_recognition_model_name='korean_PP-OCRv5_mobile_rec',text_recognition_model_dir=str(recognizer),
                    device='cpu',cpu_threads=4,enable_mkldnn=False,enable_hpi=False,enable_cinn=False,
                    use_doc_orientation_classify=False,use_doc_unwarping=False,use_textline_orientation=False,
                    text_rec_score_thresh=0.0,text_det_limit_side_len=1800,text_det_limit_type='max',
                    text_det_thresh=0.3,text_det_box_thresh=0.6,text_det_unclip_ratio=1.5)
            if request['action']=='check':
                reply(dict(ok=True,version=paddle.__version__));continue
            import numpy as np
            from PIL import Image
            with Image.open(request['image']) as original:
                original_width,original_height=original.size
                image=original.convert('RGB')
                image.thumbnail((1800,1800),Image.Resampling.LANCZOS)
                scale_x=original_width/image.width;scale_y=original_height/image.height
                array=np.asarray(image)[:,:,::-1].copy()
            results=engine.predict(array)
            if len(results)!=1:raise ValueError('Expected one image result')
            native=results[0].json
            if isinstance(native,str):native=json.loads(native)
            data=native.get('res',native)
            rows=arrange(data['rec_texts'],data['rec_polys'],data['rec_scores'])
            # Downstream receipt/PDF parsers keep using coordinates of the supplied image.
            for row in rows:
                row['top']*=scale_y;row['bottom']*=scale_y
                for word in row['words']:
                    word['left']*=scale_x;word['right']*=scale_x
                    word['top']*=scale_y;word['bottom']*=scale_y
            reply(dict(ok=True,text='\n'.join(row['text'] for row in rows),rows=rows))
        except Exception as error:
            traceback.print_exc(file=sys.stderr)
            reply(dict(ok=False,error=type(error).__name__+': '+str(error)[-700:]))

if __name__=='__main__':main()
