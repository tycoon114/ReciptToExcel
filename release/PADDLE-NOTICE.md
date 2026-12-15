# PaddleOCR 동봉 환경 고지

PaddlePaddle 3.3.1, PaddleOCR 3.3.2, PaddleX 3.3.13, CPython 3.13.17 및 의존 패키지와 PP-OCRv5_mobile_det / PP-OCRv5_server_det / korean_PP-OCRv5_mobile_rec 모델이 포함됩니다. Python은 PSF 라이선스, Paddle 계열은 Apache License 2.0에 따라 제공됩니다. 개별 패키지의 LICENSE 및 dist-info 고지를 ocr/python/Lib/site-packages 안에 그대로 포함했습니다.

Microsoft Visual C++ 런타임 DLL도 Python 실행 파일 옆에 포함됩니다. Microsoft 사용 조건: https://aka.ms/VCRedistLicense . Java 런타임 고지는 RUNTIME-NOTICE.md 및 runtime/legal을 참고하세요.

OCR은 PC 안에서 실행하며 모델을 자동 다운로드하지 않습니다. 국세청 조회는 별도 인터넷 연결과 인증키가 필요합니다. Windows 보안 정책은 변경하지 않습니다. 특정 PC에서 보안 정책으로 구성요소가 차단되면 Paddle 실행 확인의 오류를 확인하고 Windows OCR을 선택할 수 있습니다.
