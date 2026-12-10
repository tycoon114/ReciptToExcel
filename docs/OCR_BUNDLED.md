# 1.0.1 영수증 인식

새 설치의 기본값은 Windows OCR입니다. OCR 설정에서 PaddleOCR을 선택하고 Paddle 실행 확인 후 저장하세요. 기존 결과를 바꾸려면 자료 가져오기 → 영수증 사진 연결에서 이 파일 다시 읽기를 누릅니다. 경량 검출 모델과 한국어 인식 모델을 ZIP에 포함하여 Python 설치나 모델 다운로드가 필요 없습니다. OCR은 오인식할 수 있으므로 연결 전 날짜와 금액을 원본과 대조하세요.

개발자 빌드: build-release.ps1 -PaddleBundle <ocr 폴더> . 해당 폴더는 python/python.exe, 모델, 모델 해시 목록, prepare-model-cache.py를 포함해야 합니다. ZIP을 다른 위치로 옮기면 동봉 경로를 다시 찾습니다. 한글 모델 경로는 짧은 경로 또는 사용자별 모델 캐시로 처리합니다. 개인 설정·DB·영수증·국세청 키를 배포 파일에 넣지 마세요.

빌드에 -ManualDirectory <1.0.1 PDF 폴더>를 함께 전달하면 사용방법 및 OCR 안내 PDF도 포함됩니다. 동봉 준비 스크립트 원본은 release/prepare-model-cache.py입니다. 모델별 파일 SHA-256 목록인 models-manifest.json을 ocr 폴더에 함께 둡니다.
