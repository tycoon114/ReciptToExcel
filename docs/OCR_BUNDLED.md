# 1.1.0 동봉 OCR

새 설치 기본값은 Windows OCR입니다. 기존 사용자는 저장한 선택을 유지합니다. OCR 설정에서 PaddleOCR을 선택하고 Paddle 실행 확인 후 저장합니다. 기존 경비 지출장부의 검토 →에서 사진 다시 읽기를 누르면 기존 자료를 다시 읽습니다. 직접 수정한 품명은 유지합니다.

배포 ZIP의 ocr 폴더에 Python·Paddle 라이브러리·C++ 런타임·PP-OCRv5_mobile_det·PP-OCRv5_server_det·korean_PP-OCRv5_mobile_rec 모델을 포함합니다. 고객은 별도 설치·모델 다운로드를 하지 않습니다. 폴더를 분리하지 마세요. 보안 정책 차단은 자동 해제하지 않습니다.

빌드: build-release.ps1 -SkipTests -JdkHome <JDK> -PaddleBundle <ocr 폴더> -ManualDirectory <1.1.0 PDF 폴더>. 첫 실행 사용자 데이터와 인증키는 동봉하지 않습니다.

OCR 설정에서 경량 모델과 서버 모델을 모두 선택할 수 있습니다. 모델 파일은 자동으로 다운로드하지 않고 ZIP 동봉 파일을 사용합니다. 기존에 저장한 모델 선택은 재실행 후에도 유지합니다. 새 설치는 Windows OCR 및 경량 검출 모델을 기본값으로 둡니다.
