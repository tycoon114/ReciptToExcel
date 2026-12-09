package kr.local.receipts;

import java.io.*;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** 원본 종류별 추출 내역을 한 파일에 담습니다. 집계 포함 행만 거래 시트에 출력하고 보류·중복 제외·취소 검토는 검토내역에 남깁니다. */
final class ImportWorkbook {
    static byte[] create(List<ImportAnalysis.Document> documents, String month) throws IOException {
        return create(documents,month,Map.of());
    }
    static byte[] create(List<ImportAnalysis.Document> documents,String month,Map<String,List<ImportReceiptLinks.Picture>> pictures) throws IOException {
        try (var book = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            write(book, "안내", new String[]{"항목", "내용"}, List.of(
                    new Object[]{"조회 범위", month.isEmpty() ? "등록 자료 전체" : month + " · 자료별 거래일/작성일 기준"},
                    new Object[]{"자료 성격", "PDF·엑셀 원본에서 추출한 대조용 내역 · 원본 확인 후 사용"},
                    new Object[]{"통합내역", "카드·계좌·세금계산서를 날짜순으로 모은 내역 · 자료별 시트는 개발 대조용"},
                    new Object[]{"합산 기준", "통합내역과 자료별 시트는 집계 포함 행만 출력 · 보류·중복 제외는 검토내역에 보관 · 카드·매입 세금계산서 중복 공제는 별도 검토"},
                    new Object[]{"부가세", "카드와 매입 세금계산서 공제 후보를 별도 소계로 표시 · 중복 공제 보류·제외 반영 · 세무사 확인 필요"},
                    new Object[]{"테스트 조회", "조회구분이 테스트 조회인 행은 가상 응답을 사용한 개발 자료"},
                    new Object[]{"금액 검증", "카드・세금계산서의 공급가액＋부가세＝합계금액 확인 · 차이는 원본 통화 기준 · 일치해도 공제 가능을 뜻하지 않습니다."},
                    new Object[]{"차액 보완", "카드 엑셀만 적용 · 원본 공급가액·부가세는 유지하고 검토 적용 금액 열에 차액 보완 표시 · 면세·봉사료 또는 불명확한 금액은 보류"},
                    new Object[]{"빈칸", "확인하지 못했거나 원본에 없는 값 · 0원과 구분"},
                    new Object[]{"세금계산서", "매출·매입 미지정 문서는 거래 상대방 확인 필요 · 당사 사업자번호 출력 제외"},
                    new Object[]{"영수증 사진", "카드 거래에 연결된 증빙만 통합내역에 삽입 · 사진 금액은 합산하지 않음 · 사진은 엑셀 파일에 포함"},
                    new Object[]{"처리현황", "미분석·일부 추출·실패한 페이지를 확인하세요. 날짜 미확인 행은 월 필터 시 제외됩니다."}));
            var cards = new ArrayList<Object[]>();
            var accounts = new ArrayList<Object[]>();
            var invoices = new ArrayList<Object[]>();
            var states = new ArrayList<Object[]>();
            var combined = new ArrayList<Object[]>();
            var pictureMembers = new IdentityHashMap<Object[],String>();
            var vatDetails = new ArrayList<Object[]>();
            var cancellationDetails = new ArrayList<Object[]>();
            var pendingCancellationLinks = new HashSet<String>();
            long beforeCancellation = 0, cancellationAdjustment = 0, cancellationHeld = 0, cancellationPending = 0;
            var duplicateDetails = new ArrayList<Object[]>();
            var held = new LinkedHashMap<String,long[]>();
            var references = new HashMap<String,String>();
            var sourceRows = new HashMap<String,ImportAnalysis.Transaction>();
            var cancellationByMember = new HashMap<String,ImportCardCancellations.Review>();
            for(var doc:documents)for(var entry:doc.cancellationReviews().entrySet())cancellationByMember.put(doc.file().id()+"/"+entry.getKey(),entry.getValue());
            // A coarse group may also contain different-time transactions which were never comparison targets.
            var comparisonTargets = new HashSet<String>();
            for (var doc : documents) for (var review : doc.duplicateReviews().values())
                if (!"PRIMARY".equals(review.status())) comparisonTargets.add(review.representative());
            for (var doc : documents) for (var row : doc.analysis().rows()) {
                sourceRows.put(ImportCardCancellations.member(doc,row),row);
                references.put(ImportTransactionDuplicates.member(doc.file().id(),row.annotationKey()),
                        doc.file().name()+" · "+location(row)+" · "+row.line()+"행");
            }
            long cardCount = 0, vatTotal = 0, candidateTotal = 0, excludedTotal = 0;
            long missingVat = 0, unknownCurrency = 0, pending = 0, tested = 0, live = 0, reviewed = 0;
            for (var document : documents) {
                var file = document.file(); var result = document.analysis();
                var taxByRow = new HashMap<String, ImportAnalysis.CardReview>();
                for (var tax : result.cardReviews()) taxByRow.put(reviewKey(tax.page(), tax.line(), tax.sheet()), tax);
                long count = result.rows().stream().filter(row -> included(row, month)).count();
                states.add(new Object[]{file.name(), label(file.kind()), status(result.status()), count, result.analyzedAt(),
                        "", "", file.id(), document.currencySetting()==null||document.currencySetting().currency().isEmpty()?"원본 통화 사용":"KRW(원화) · 사용자 확인", document.currencySetting()==null?"":document.currencySetting().updatedAt()});
                for (var issue : result.issues()) states.add(new Object[]{file.name(), label(file.kind()), "확인 필요", null,
                        result.analyzedAt(), issue.sheet() != null && !issue.sheet().isBlank() ? issue.sheet() : issue.page() == 0 ? null : issue.page(), issue.message(), file.id()});
                for (var row : result.rows()) {
                    if (!included(row, month)) continue;
                    var effectiveDescription = ImportAnnotations.effectiveDescription(row, document.annotations().get(row.annotationKey()));
                    var supplement = append(supplementCells(document.annotations().get(row.annotationKey()), file.kind(), row.description()),completionCells(row,file.kind()));
                    var cardTax = taxByRow.get(reviewKey(row.page(), row.line(), row.sheet()));
                    var tax = taxCells(cardTax, file.kind() == ImportFiles.Kind.CARD_PDF);
                    var invoiceTax=file.kind()==ImportFiles.Kind.TAX_INVOICE?ImportInvoiceVat.evaluate(document,row):null;
                    if(invoiceTax!=null) {
                        var value=document.annotations().get(row.annotationKey());
                        tax=new Object[]{"","기재자료·사용자 입력",value==null?"":value.updatedAt(),invoiceTax.label(),invoiceTax.candidateVat(),invoiceTax.reason(),invoiceTax.ruleVersion()};
                    }
                    var duplicate = ImportTransactionDuplicates.review(document,row);
                    boolean aggregate = ImportTransactionDuplicates.included(document,row);
                    var duplicateCells = new Object[]{duplicate == null ? "집계 포함" : duplicate.label(), aggregate ? "포함" : ImportTransactionDuplicates.pending(duplicate) ? "보류" : "중복 제외",
                            duplicate == null ? "" : references.getOrDefault(duplicate.representative(),"비교 대상 없음"),
                            duplicate == null ? "" : duplicate.reason(), duplicate == null ? "" : duplicate.decidedAt()};
                    boolean actualComparison = duplicate != null && (!"PRIMARY".equals(duplicate.status())
                            || comparisonTargets.contains(ImportTransactionDuplicates.member(file.id(),row.annotationKey())));
                    if (actualComparison) duplicateDetails.add(append(new Object[]{label(file.kind()),row.date(),row.time(),row.party(),row.amount(),row.deposit(),row.withdrawal(),row.currency(),file.name(),location(row)},duplicateCells));
                    if (ImportTransactionDuplicates.pending(duplicate)) {
                        String key = label(file.kind())+" / "+(row.currency().isBlank()?"통화 미확인":row.currency());
                        long[] values = held.computeIfAbsent(key,ignored->new long[6]);
                        values[0]++; values[1]+=row.amount()==null?0:row.amount();
                        values[2]+=row.deposit()==null?0:row.deposit(); values[3]+=row.withdrawal()==null?0:row.withdrawal();
                        if(file.kind()!=ImportFiles.Kind.ACCOUNT_PDF && row.amount()==null)values[4]++;
                        values[5]+=row.vat()==null?0:row.vat();
                    }
                    var cancellation = ImportCardCancellations.review(document,row);
                    var cancellationCells = cancellationCells(document,row,cardTax,references);
                    if(file.kind()==ImportFiles.Kind.CARD_PDF) {
                        tax[4]=ImportCardCancellations.effective(document,row,cardTax);
                        if(cancellation!=null) {
                            tax[3]=cancellation.label();tax[5]=cancellation.reason();
                            if(cardTax!=null && "ORIGINAL".equals(cancellation.role()))tax[5]+=" 원거래 검토: "+cardTax.displayReason();
                            if(aggregate && cancellation.needsReview()) {
                                if("CANCELLATION".equals(cancellation.role()))pendingCancellationLinks.add(ImportCardCancellations.member(document,row));
                                else pendingCancellationLinks.addAll(cancellation.candidates());
                            }
                            if(aggregate && "CANCELLATION".equals(cancellation.role())) {
                                var original=sourceRows.get(cancellation.original());var originReview=cancellationByMember.get(cancellation.original());
                                cancellationDetails.add(new Object[]{row.date(),row.party(),row.amount(),row.vat(),cancellation.label(),
                                        original==null?"":original.date(),original==null?null:original.amount(),references.getOrDefault(cancellation.original(),""),
                                        originReview==null?null:originReview.baseVat(),cancellation.adjustmentVat(),originReview==null?null:originReview.heldVat(),
                                        cancellation.crossMonth()?"다른 월 · 신고기간 확인":"",cancellation.reason(),file.name(),location(row),ImportCardCancellations.remaining(originReview,cancellation),row.currency(),cancellation.needsReview()?"필요":""});
                            }
                        }
                    }
                    var vatDuplicate=ImportVatDuplicates.review(document,row);
                    if(vatDuplicate!=null){tax[4]=vatDuplicate.effectiveVat();tax[3]=vatDuplicate.label();tax[5]=vatDuplicate.reason();}
                    if (!aggregate) tax[4] = null;
                    if (aggregate && file.kind() == ImportFiles.Kind.CARD_PDF) {
                        cardCount++;
                        boolean krw = "KRW".equals(row.currency());
                        if (!krw) unknownCurrency++;
                        else if (row.vat() == null) missingVat++;
                        else vatTotal += row.vat();
                        if(krw) {
                            Long base=cancellation==null?ImportCardCancellations.base(row,cardTax):cancellation.baseVat();
                            beforeCancellation+=base==null?0:base;
                            cancellationAdjustment+=cancellation==null || cancellation.adjustmentVat()==null?0:cancellation.adjustmentVat();
                            cancellationHeld+=cancellation==null || cancellation.heldVat()==null?0:cancellation.heldVat();
                            Long effective=ImportVatDuplicates.effective(document,row,ImportCardCancellations.effective(document,row,cardTax));
                            candidateTotal+=effective==null?0:effective;
                        }
                        if(ImportCardCancellations.needsReview(document,row,cardTax)||vatDuplicate!=null&&vatDuplicate.needsReview())pending++;
                        if (cardTax != null) {
                            reviewed++;
                            if ("TEST".equals(cardTax.mode())) tested++; else if ("LIVE".equals(cardTax.mode())) live++;
                            if (krw && "NON_DEDUCTIBLE".equals(cardTax.review().code()) && row.effectiveVat() != null)
                                excludedTotal += row.effectiveVat();
                        }
                        vatDetails.add(append(new Object[]{row.date(), row.party(), row.businessNumber(), tax[0], row.amount(),
                                row.vat(), tax[4], tax[3], tax[5], tax[1], row.currency(), file.name(), location(row)}, append(supplement,cancellationCells)));
                    }
                    if (aggregate) {
                        var combinedRow=append(new Object[]{row.date(), label(file.kind()), row.party(), row.amount(), row.supply(), row.vat(),
                            row.deposit(), row.withdrawal(), row.balance(), row.type(), row.reference(), row.originalReference(),
                            row.businessNumber(), row.time(), row.currency(), effectiveDescription, row.warning(), file.name(), location(row), file.id()}, append(append(append(tax, amountCells(row, file.kind())), supplement), cancellationCells));
                        combined.add(combinedRow);
                        if(file.kind()==ImportFiles.Kind.CARD_PDF)pictureMembers.put(combinedRow,ImportReceiptLinks.member(document,row));
                    }
                    if (aggregate && file.kind() == ImportFiles.Kind.CARD_PDF) cards.add(append(new Object[]{row.date(), row.time(), row.type(),
                            row.party(), row.businessNumber(), row.reference(), row.originalReference(), row.amount(), row.supply(), row.vat(),
                            row.currency(), effectiveDescription, row.warning(), file.name(), location(row), row.line(), file.id()}, append(append(append(append(tax, amountCells(row, file.kind())), supplement), duplicateCells), cancellationCells)));
                    if (aggregate && file.kind() == ImportFiles.Kind.ACCOUNT_PDF) accounts.add(append(new Object[]{row.date(), row.time(), row.party(),
                            row.deposit(), row.withdrawal(), row.balance(), row.currency(), effectiveDescription, row.warning(), file.name(), location(row), row.line(), file.id()}, append(supplement, duplicateCells)));
                    if (aggregate && file.kind() == ImportFiles.Kind.TAX_INVOICE) invoices.add(append(new Object[]{row.type(), row.date(), row.party(),
                            row.businessNumber(), row.reference(), row.originalReference(), row.supply(), row.vat(), row.amount(), effectiveDescription,
                            row.warning(), file.name(), location(row), file.id()}, append(append(append(amountCells(row, file.kind()), supplement), duplicateCells),
                                    new Object[]{tax[3],tax[4],tax[5],invoiceTax.ruleVersion()})));
                }
            }
            cancellationPending=pendingCancellationLinks.size();
            combined.sort(Comparator.comparing((Object[] row) -> row[0].toString().isEmpty() ? "9999-99-99" : row[0].toString())
                    .thenComparing(row -> row[1].toString()).thenComparing(row -> row[17].toString()));
            var combinedWithReceipts=receiptRows(combined,pictureMembers,pictures);
            write(book, "통합내역", new String[]{"거래일 / 작성일", "자료 종류", "거래처", "총액 / 이용금액", "공급가액", "부가세", "계좌 입금액", "계좌 출금액", "계좌 잔액", "거래 구분", "승인 / 문서번호", "원승인 / 원문서번호", "거래처 사업자번호", "시각", "통화", "적요 / 품목", "추출 확인사항", "원본 파일", "원본 위치", "자료 ID", "과세유형", "조회구분", "조회일시", "부가세 검토", "공제 후보 세액", "검토 사유", "검토 규칙버전", "금액 검증", "금액 차이 (공급가액+부가세-합계)", "금액 검증 사유", "취소·수정 안내", "사용 목적", "업무 관련성", "사용자 메모", "사용 목적 입력 상태", "사용자 확인일시", "보완 저장일시", "보완 후 검토", "원본 적요", "검토 적용 공급가액", "검토 적용 부가세", "금액 보완 상태", "금액 보완 근거", "원본 면세금액", "원본 봉사료", "조정 전 공제 후보", "취소 조정 세액", "검토 보류 후보", "취소 연결 상태", "연결 원본 위치", "취소 검토 사유", "영수증 사진", "연결 영수증"}, combinedWithReceipts);
            embedReceipts(book,combinedWithReceipts,pictureMembers,pictures);
            var summary = new ArrayList<Object[]>(List.of(
                    new Object[]{"조회 범위", month.isEmpty() ? "등록 자료 전체" : month, "거래일 기준 · 카드 내역만 집계"},
                    new Object[]{"조회 출처", "테스트 " + tested + "건 / 실제 " + live + "건", tested > 0 ? "테스트 응답 포함 · 실제 신고·제출용 금액이 아닙니다." : "실제 조회 여부와 검토 사유를 거래별로 확인하세요."},
                    new Object[]{"카드 거래", cardCount, "월 범위 내 등록 카드 내역 건수"},
                    new Object[]{"카드 부가세 합계 (원)", cardCount == 0 || cardCount == unknownCurrency + missingVat ? null : vatTotal, "원화로 확인된 원본 기재 세액 · 취소·검토 필요 포함"},
                    new Object[]{"공제 후보 세액 (원)", reviewed == 0 ? null : candidateTotal, "취소·중복 공제 조정 후 카드 소계 · 최종 환급액 아님"},
                    new Object[]{"불공제 분류 세액 (원)", reviewed == 0 ? null : excludedTotal, "불공제로 분류된 원화 카드 세액 · 최종 판단은 검토 필요"},
                    new Object[]{"검토 필요 / 미조회 (건)", pending, "세액·사업자번호·용도 등 추가 확인 대상"},
                    new Object[]{"원화 세액 미기재 (건)", missingVat, "부가세 합계에 포함되지 않음 · 0원과 구분"},
                    new Object[]{"원화 미확인 (건)", unknownCurrency, "금액 집계 제외 · 통화 확인 필요"},
                    new Object[]{"최종 납부 / 환급 예상액", "산정 전", "매출세액·매입 공제 검토·증빙 중복 제거 등을 반영한 최종 계산은 아직 제공하지 않습니다."},
                    new Object[]{"세금계산서", "요약 합산 제외", "아래 매입 공제 후보 소계와 중복 조정 후 합계에서 확인하세요. 원본 거래금액을 카드 사용액과 합산하지 않습니다."}));
            summary.add(new Object[]{"취소 조정 전 공제 후보 (원)",reviewed==0?null:beforeCancellation,"집계 대상 원거래의 공제 후보"});
            summary.add(new Object[]{"취소 조정 세액 (원)",cancellationAdjustment,"원거래 공제 후보를 취소 행에서 음수로 조정 · 사용액 중복 차감 없음"});
            summary.add(new Object[]{"취소 검토 보류 후보 (원)",cancellationHeld,"취소 세액 미확인·연결 미확정·세액 모순·복수 취소와 관련된 원거래 후보를 소계에서 보류"});
            summary.add(new Object[]{"취소·환불 검토 필요 (건)",cancellationPending,cancellationPending>0?"미연결 취소 등 미완료 건이 있어 잠정 소계입니다. 세무사 확인 필요":"취소 조정은 환급 확정이나 세무 신고 완료를 뜻하지 않습니다."});
            summary.add(new Object[]{"중복 집계 기준", "미결 새 후보 집계 보류", "통합내역·자료별 거래 시트·카드 부가세 합계는 집계 포함 행만 사용합니다. 보류·중복 제외 건은 검토내역 시트의 ‘거래 중복’ 항목에서 확인하세요."});
            for (var entry : held.entrySet()) {
                var h=entry.getValue(); String name=entry.getKey();
                summary.add(new Object[]{"집계 보류 건수 · "+name,h[0],"기존 거래는 포함 · 새 미결 후보만 보류"});
                if (name.startsWith("계좌 입출금")) {
                    summary.add(new Object[]{"보류 입금액 · "+name,h[2],"입금·출금 별도 표시"});
                    summary.add(new Object[]{"보류 출금액 · "+name,h[3],"입금·출금 별도 표시"});
                } else summary.add(new Object[]{"보류 거래금액 · "+name,h[1],"원본 부호 유지 · 금액 미기재 "+h[4]+"건"});
                summary.add(new Object[]{"보류 원본 부가세 · "+name,h[5],"원본 세액이며 공제 후보나 환급액이 아닙니다."});
            }
            if(held.isEmpty())summary.add(new Object[]{"집계 보류 건수",0,"미결 중복 후보 없음"});
            summary.addAll(invoiceSummaryRows(documents,month));
            summary.addAll(vatDuplicateSummary(documents,month));
            summary.addAll(annotationSummaryRows(documents,month));
            long completedCount=0,computedVat=0;
            for(var doc:documents)if(doc.file().kind()==ImportFiles.Kind.CARD_PDF)for(var row:doc.analysis().rows())
                if(included(row,month)&&ImportTransactionDuplicates.included(doc,row)&&row.amountCompletion().completed()){
                    completedCount++;if("KRW".equals(row.currency())&&row.vat()==null)computedVat+=row.effectiveVat();
                }
            summary.add(new Object[]{"카드 차액 보완 (건)",completedCount,"원본 공급가액·부가세는 보존 · 검토 적용 금액과 금액 보완 근거 열 확인"});
            summary.add(new Object[]{"카드 차액 보완 부가세 (원)",computedVat,"원화 · 총액-원본 공급가액으로 보완한 세액 · 원본 기재 세액 합계와 구분 · 공제 확정 아님"});
            summary.addAll(registrationRows(documents, month));
            write(book, "부가세 요약", new String[]{"항목", "금액 / 건수", "산정 범위 / 안내"}, summary);
            vatDetails.sort(Comparator.comparing(row -> Objects.toString(row[0], "")));
            write(book, "카드 부가세 검토", new String[]{"거래일", "거래처", "사업자번호", "과세유형", "이용금액", "원본 부가세", "공제 후보 세액", "부가세 검토", "검토 사유", "조회구분", "통화", "원본 파일", "원본 위치", "사용 목적", "업무 관련성", "사용자 메모", "사용 목적 입력 상태", "사용자 확인일시", "보완 저장일시", "보완 후 검토", "원본 적요", "검토 적용 공급가액", "검토 적용 부가세", "금액 보완 상태", "금액 보완 근거", "원본 면세금액", "원본 봉사료", "조정 전 공제 후보", "취소 조정 세액", "검토 보류 후보", "취소 연결 상태", "연결 원본 위치", "취소 검토 사유"}, vatDetails);
            book.setSheetOrder("부가세 요약", 0);
            book.setSheetOrder("카드 부가세 검토", 1);
            book.setSheetOrder("통합내역", 2);
            book.setActiveSheet(0); book.setSelectedTab(0);
            write(book, "카드내역", new String[]{"사용일자", "시각", "구분", "가맹점", "거래처 사업자번호", "승인번호", "원승인번호", "이용금액", "공급가액", "부가세", "통화", "적요", "추출 확인사항", "원본 파일", "페이지 / 시트", "원본 행", "자료 ID", "과세유형", "조회구분", "조회일시", "부가세 검토", "공제 후보 세액", "검토 사유", "검토 규칙버전", "금액 검증", "금액 차이 (공급가액+부가세-합계)", "금액 검증 사유", "취소·수정 안내", "사용 목적", "업무 관련성", "사용자 메모", "사용 목적 입력 상태", "사용자 확인일시", "보완 저장일시", "보완 후 검토", "원본 적요", "검토 적용 공급가액", "검토 적용 부가세", "금액 보완 상태", "금액 보완 근거", "원본 면세금액", "원본 봉사료", "중복 검토", "집계 반영", "비교 대상", "중복 검토 사유", "중복 판단일시", "조정 전 공제 후보", "취소 조정 세액", "검토 보류 후보", "취소 연결 상태", "연결 원본 위치", "취소 검토 사유"}, cards);
            write(book, "계좌입출금", new String[]{"거래일자", "시각", "거래 상대방", "입금액", "출금액", "거래 후 잔액", "통화", "적요", "추출 확인사항", "원본 파일", "페이지 / 시트", "원본 행", "자료 ID", "사용 목적", "업무 관련성", "사용자 메모", "사용 목적 입력 상태", "사용자 확인일시", "보완 저장일시", "보완 후 검토", "원본 적요", "검토 적용 공급가액", "검토 적용 부가세", "금액 보완 상태", "금액 보완 근거", "원본 면세금액", "원본 봉사료", "중복 검토", "집계 반영", "비교 대상", "중복 검토 사유", "중복 판단일시"}, accounts);
            write(book, "세금계산서", new String[]{"매출·매입", "작성일자", "거래처", "거래처 사업자번호", "문서 번호", "원문서 번호", "공급가액", "부가세", "합계금액", "품목·수정 사유", "추출 확인사항", "원본 파일", "페이지 / 시트", "자료 ID", "금액 검증", "금액 차이 (공급가액+부가세-합계)", "금액 검증 사유", "취소·수정 안내", "사용 목적", "업무 관련성", "사용자 메모", "사용 목적 입력 상태", "사용자 확인일시", "보완 저장일시", "보완 후 검토", "원본 적요", "검토 적용 공급가액", "검토 적용 부가세", "금액 보완 상태", "금액 보완 근거", "원본 면세금액", "원본 봉사료", "중복 검토", "집계 반영", "비교 대상", "중복 검토 사유", "중복 판단일시", "부가세 검토", "공제 후보 세액", "검토 사유", "검토 규칙버전"}, invoices);
            write(book, "처리현황", new String[]{"원본 파일", "자료 종류", "분석 상태", "범위 내 추출 건수", "분석일시", "확인 페이지", "안내", "자료 ID", "파일 통화 보완", "통화 보완 저장일시"}, states);
            write(book,"검토내역",ImportReviewRows.HEADINGS,ImportReviewRows.combine(duplicateDetails,vatDuplicateRows(documents,month),cancellationDetails));
            book.setSheetOrder("검토내역",3);
            book.write(out);
            return out.toByteArray();
        }
    }

    static boolean hasTransactions(List<ImportAnalysis.Document> documents, String month) {
        return documents.stream().filter(document -> document.file().kind() != ImportFiles.Kind.RECEIPT_PHOTO)
                .anyMatch(document -> document.analysis().rows().stream().anyMatch(row -> included(row, month) && ImportTransactionDuplicates.included(document,row)));
    }

    private static List<Object[]> vatDuplicateRows(List<ImportAnalysis.Document> documents,String month) {
        var output=new ArrayList<Object[]>();var locations=new HashMap<String,String>();var groups=new HashMap<String,List<String>>();
        for(var doc:documents)for(var row:doc.analysis().rows()){
            locations.put(ImportVatDuplicates.member(doc,row),doc.file().name()+" / "+location(row)+" / "+row.line()+"행");
            var review=ImportVatDuplicates.review(doc,row);if(review!=null&&!review.members().isEmpty())groups.put(review.groupId(),review.members());
        }
        for(var doc:documents)for(var row:doc.analysis().rows()){
            var review=ImportVatDuplicates.review(doc,row);if(review==null||!included(row,month))continue;
            output.add(new Object[]{label(doc.file().kind()),row.date(),row.party(),row.businessNumber(),row.amount(),row.vat(),review.baseVat(),review.effectiveVat(),
                review.excludedVat(),review.heldVat(),review.label(),review.needsReview()?"필요":"",review.reason(),doc.file().name(),location(row),
                groups.getOrDefault(review.groupId(),List.of()).stream().filter(key->!key.equals(ImportVatDuplicates.member(doc,row))).limit(20).map(key->locations.getOrDefault(key,key)).collect(java.util.stream.Collectors.joining(" / "))+(groups.getOrDefault(review.groupId(),List.of()).size()>21?" / 나머지 비교 행은 이 시트의 같은 판단 내역에서 확인":""),review.decidedAt(),row.currency()});
        }
        return output;
    }
    private static List<Object[]> vatDuplicateSummary(List<ImportAnalysis.Document> documents,String month) {
        long excluded=0,held=0,total=0;var pending=new HashSet<String>();
        for(var doc:documents){
          var taxes=new HashMap<String,ImportAnalysis.CardReview>();
          for(var tax:doc.analysis().cardReviews())taxes.put(reviewKey(tax.page(),tax.line(),tax.sheet()),tax);
          for(var row:doc.analysis().rows()){
            if(!included(row,month)||!ImportTransactionDuplicates.included(doc,row)||!"KRW".equals(row.currency()))continue;
            if(doc.file().kind()!=ImportFiles.Kind.CARD_PDF&&!(doc.file().kind()==ImportFiles.Kind.TAX_INVOICE&&"매입".equals(row.type())))continue;
            var cross=ImportVatDuplicates.review(doc,row);
            Long base;
            if(doc.file().kind()==ImportFiles.Kind.TAX_INVOICE)base=ImportInvoiceVat.evaluate(doc,row).candidateVat();
            else {var tax=taxes.get(reviewKey(row.page(),row.line(),row.sheet()));base=ImportCardCancellations.effective(doc,row,tax);}
            Long value=ImportVatDuplicates.effective(doc,row,base);total+=value==null?0:value;
            if(cross!=null){excluded+=cross.excludedVat()==null?0:cross.excludedVat();held+=cross.heldVat()==null?0:cross.heldVat();if(cross.needsReview())pending.add(cross.groupId());}
          }
        }
        return List.of(new Object[]{"중복 공제 조정 후 공제 후보 합계 (원)",total,"카드 + 매입 세금계산서 조정 후 소계 · 미확인 추가 후보 보류 · 환급 확정액 아님"},
            new Object[]{"중복 제외 세액 (원)",excluded,"다른 증빙에서 한 번 반영하여 제외한 후보 · 불공제와 별도"},
            new Object[]{"중복 공제 보류 후보 (원)",held,"미확인·나중에 확인 또는 세액·용도·취소 검토로 보류한 후보 · 불공제와 별도"},
            new Object[]{"중복 공제 검토 필요 (건)",pending.size(),"카드·매입 세금계산서 비교 묶음 수 · 검토내역 시트의 ‘중복 공제’ 항목에서 확인"});
    }
    private static List<Object[]> invoiceSummaryRows(List<ImportAnalysis.Document> documents,String month) {
        long count=0,vat=0,candidate=0,excluded=0,pending=0,missing=0,unknown=0;
        for(var doc:documents)if(doc.file().kind()==ImportFiles.Kind.TAX_INVOICE)for(var row:doc.analysis().rows()) {
            if(!included(row,month)||!ImportTransactionDuplicates.included(doc,row))continue;
            var review=ImportInvoiceVat.evaluate(doc,row);
            if("REVIEW".equals(review.code())||ImportVatDuplicates.review(doc,row)!=null&&ImportVatDuplicates.review(doc,row).needsReview())pending++;
            if(!"매입".equals(row.type()))continue;
            count++;if(row.vat()==null)missing++;
            if(!"KRW".equals(row.currency())){unknown++;continue;}
            vat+=row.vat()==null?0:row.vat();Long effective=ImportVatDuplicates.effective(doc,row,review.candidateVat());candidate+=effective==null?0:effective;
            if("NON_DEDUCTIBLE".equals(review.code())&&row.vat()!=null)excluded+=row.vat();
        }
        return List.of(new Object[]{"매입 세금계산서 건수",count,"집계 포함 매입만 · 매출 제외"},
                new Object[]{"매입 세금계산서 원본 부가세 합계 (원)",vat,"기재 원화 세액 · 세액 미기재 "+missing+"건 / 외화·통화 미확인 "+unknown+"건"},
                new Object[]{"매입 세금계산서 공제 후보 소계 (원)",candidate,"카드 소계와 별도 · 중복 공제 보류·제외 반영 · 환급 확정 아님"},
                new Object[]{"매입 세금계산서 불공제 검토 세액 (원)",excluded,"개인용·거래처 식사·접대 등 입력에 따른 제외 세액"},
                new Object[]{"세금계산서 검토 필요 (건)",pending,"사용 목적·업무 관련성·금액·구분·수정 여부 등 확인"});
    }
    private static List<Object[]> annotationSummaryRows(List<ImportAnalysis.Document> documents,String month){
        long empty=0,entered=0,confirmed=0,excluded=0;
        for(var doc:documents)if(doc.file().kind()!=ImportFiles.Kind.RECEIPT_PHOTO)for(var row:doc.analysis().rows()){
            if(!included(row,month))continue;
            if(!ImportTransactionDuplicates.included(doc,row)){excluded++;continue;}
            switch(ImportAnnotations.status(doc.annotations().get(row.annotationKey()))){case "CONFIRMED"->confirmed++;case "ENTERED"->entered++;default->empty++;}
        }
        return List.of(new Object[]{"사용 목적 미입력 (건)",empty,"사용 목적 미선택 또는 업무 관련성 미확인 · 집계 포함 거래 기준"},
            new Object[]{"사용 목적 입력됨 (건)",entered,"내용 입력 후 사용자 확인 전 · 수정 후 재확인 필요 포함"},
            new Object[]{"사용 목적 사용자 확인 완료 (건)",confirmed,"거래 설명에 대한 사용자 확인 · 영수증 연결 확인이나 세무상 공제 확정과 별개"},
            new Object[]{"사용 목적 현황 집계 제외 (건)",excluded,"거래 중복으로 집계 보류·제외된 원본 행 · 별도 열람 가능"});
    }
    private static List<Object[]> registrationRows(List<ImportAnalysis.Document> documents, String month) {
        var values = new ArrayList<Object[]>();
        values.add(new Object[]{"자료 등록 현황", "등록 자료 없음 ≠ 실제 거래 없음", "파일이 있어도 미분석·날짜 미확인 내역은 선택 월에서 빠질 수 있습니다. [개발 테스트]는 생성한 가상 내역입니다."});
        for (var kind : ImportFiles.Kind.values()) {
            var files = documents.stream().filter(document -> document.file().kind() == kind).toList();
            long count = files.stream().flatMap(document -> document.analysis().rows().stream()).filter(row -> included(row, month)).count();
            long selectedFiles = files.stream().filter(document -> document.analysis().rows().stream().anyMatch(row -> included(row, month))).count();
            long unchecked = files.stream().filter(document -> document.analysis().analyzedAt().isEmpty()
                    || !document.analysis().status().equals("READY")
                    || document.analysis().rows().stream().anyMatch(row -> row.date().isEmpty())).count();
            boolean photo = kind == ImportFiles.Kind.RECEIPT_PHOTO;
            String state = files.isEmpty() ? "등록 자료 없음" : photo ? "등록됨 · 월 연결 전" : count > 0
                    ? count + "건 · 해당 파일 " + selectedFiles + "개" : month.isEmpty() ? "추출 내역 없음" : "선택 월 추출 내역 없음";
            String note = "전체 등록 " + files.size() + "개 · " + (photo ? "선택 자료 · 거래일 연결 전으로 월별 구분하지 않음"
                    : "거래일·작성일 기준 · 분석 대기·확인 필요 " + unchecked + "개 (전체 등록 기준)");
            values.add(new Object[]{"자료 현황 · " + label(kind), state, note});
        }
        for(var doc:documents)if(doc.currencySetting()!=null&&!doc.currencySetting().currency().isEmpty())
            values.add(new Object[]{"파일 통화 보완 · "+doc.file().name(),"KRW(원화)","통화 미기재 행을 사용자 확인으로 원화 지정 · 원본 파일·원본 추출값 보존 · "+doc.currencySetting().updatedAt()});
        return values;
    }

    static boolean included(ImportAnalysis.Transaction row, String month) { return month.isEmpty() || row.date().startsWith(month + "-"); }
    private static String reviewKey(int page, int line, String sheet) { return page + "/" + line + "/" + Objects.toString(sheet, ""); }
    private static Object[] cancellationCells(ImportAnalysis.Document document,ImportAnalysis.Transaction row,
            ImportAnalysis.CardReview tax,Map<String,String> references) {
        if(document.file().kind()!=ImportFiles.Kind.CARD_PDF)return new Object[]{null,null,null,"","",""};
        var value=ImportCardCancellations.review(document,row);
        if(value==null)return new Object[]{ImportCardCancellations.base(row,tax),0L,0L,"","",""};
        String related="ORIGINAL".equals(value.role())?value.candidates().stream().map(key->references.getOrDefault(key,key)).collect(java.util.stream.Collectors.joining(" / "))
                :references.getOrDefault(value.original(),"");
        return new Object[]{value.baseVat(),value.adjustmentVat(),value.heldVat(),value.label(),related,value.reason()};
    }
    private static Object[] completionCells(ImportAnalysis.Transaction row,ImportFiles.Kind kind){
        if(kind!=ImportFiles.Kind.CARD_PDF)return new Object[]{null,null,"","","",""};
        var value=row.amountCompletion();var input=row.cardAmountInput();
        return new Object[]{row.effectiveSupply(),row.effectiveVat(),value.label(),value.reason(),input==null?"":input.exempt(),input==null?"":input.service()};
    }
    private static Object[] supplementCells(ImportAnnotations.Value value, ImportFiles.Kind kind, String originalDescription) {
        if (value == null) return new Object[]{"", "", "", "미입력", "", "", "", originalDescription};
        String status = kind == ImportFiles.Kind.CARD_PDF ? "저장된 조회·보완 정보로 재검토" : kind == ImportFiles.Kind.TAX_INVOICE
                ? "기재자료·보완 정보로 매입 부가세 재검토" : "보완 정보 저장 · 부가세 추가 집계 안 함";
        return new Object[]{value.purpose(), value.businessRelation(), value.memo(), ImportAnnotations.label(value), value.confirmedAt(), value.updatedAt(), status, originalDescription};
    }

    private static Object[] amountCells(ImportAnalysis.Transaction row, ImportFiles.Kind kind) {
        if (kind != ImportFiles.Kind.CARD_PDF && kind != ImportFiles.Kind.TAX_INVOICE)
            return new Object[]{"", null, "", ""};
        var result = row.amountValidation();
        return new Object[]{result.label(), result.difference(), result.reason(), result.notice()};
    }

    private static Object[] taxCells(ImportAnalysis.CardReview tax, boolean card) {
        if (!card) return new Object[]{"", "", "", "", null, "", ""};
        if (tax == null) return new Object[]{"미조회", "미조회", "", "확인 필요", null, "카드 과세유형·부가세 검토를 실행해 주세요.", ""};
        return new Object[]{tax.lookup() == null ? "미조회" : tax.lookup().taxType(), tax.mode().equals("TEST") ? "테스트 조회" : tax.mode().equals("LIVE") ? "국세청 실제 조회" : "미조회",
                tax.lookup() == null ? tax.checkedAt() : tax.lookup().checkedAt(), tax.review().label(), tax.candidateVat(),
                tax.displayReason(), tax.review().ruleVersion()};
    }
    private static Object[] append(Object[] row, Object[] extra) {
        var result = Arrays.copyOf(row, row.length + extra.length);
        System.arraycopy(extra, 0, result, row.length, extra.length);
        return result;
    }
    private static Object location(ImportAnalysis.Transaction row) {
        return row.sheet() == null || row.sheet().isBlank() ? row.page() : row.sheet() + " · " + row.line() + "행";
    }
    static String label(ImportFiles.Kind kind) {
        return switch (kind) { case CARD_PDF -> "법인카드"; case ACCOUNT_PDF -> "계좌 입출금"; case TAX_INVOICE -> "세금계산서"; case RECEIPT_PHOTO -> "영수증 사진"; };
    }
    static String status(String code) {
        return switch (code) { case "READY" -> "추출 완료"; case "REVIEW" -> "원본 확인 필요"; case "FAILED" -> "분석 실패"; case "PHOTO_PENDING" -> "사진 처리 대기"; default -> "분석 대기"; };
    }
    /** Only export layout changes: source transaction arrays and persisted evidence links stay intact. */
    private static List<Object[]> receiptRows(List<Object[]> transactions,Map<Object[],String> members,
            Map<String,List<ImportReceiptLinks.Picture>> pictures) {
        var result=new ArrayList<Object[]>();
        for(var transaction:transactions) {
            result.add(transaction);
            String member=members.get(transaction);
            if(member!=null&&!pictures.getOrDefault(member,List.of()).isEmpty()) {
                // Keep date and every financial cell blank so evidence never repeats transaction amounts.
                var evidence=new Object[53];evidence[2]="위 거래의 영수증";result.add(evidence);
            }
        }
        return result;
    }
    private static void embedReceipts(XSSFWorkbook book,List<Object[]> rows,Map<Object[],String> members,
            Map<String,List<ImportReceiptLinks.Picture>> pictures) throws IOException {
        var sheet=book.getSheet("통합내역");
        int column=sheet.getRow(0).getLastCellNum()-2;
        sheet.setColumnWidth(column,48*256);sheet.setColumnWidth(column+1,48*256);
        sheet.setRowSumsBelow(false);
        var drawing=sheet.createDrawingPatriarch();var cached=new HashMap<String,Integer>();
        var style=book.createCellStyle();style.setWrapText(true);style.setVerticalAlignment(VerticalAlignment.TOP);
        for(int i=0;i<rows.size();i++) {
            String member=members.get(rows.get(i));if(member==null)continue;
            var attached=pictures.getOrDefault(member,List.of());
            if(attached.isEmpty())continue;
            var transaction=sheet.getRow(i+1);
            transaction.createCell(column).setCellValue("영수증 "+attached.size()+"장 / 왼쪽 +로 펼치기");
            int detailIndex=i+2;
            var row=sheet.getRow(detailIndex);row.setHeightInPoints(315);
            sheet.groupRow(detailIndex,detailIndex);
            row.setZeroHeight(true);
            // Summary-above outlines use the transaction row as the +/- control.
            // Set this explicitly: POI's collapse helper places the marker below the detail group.
            transaction.getCTRow().setCollapsed(true);
            var names=row.createCell(column+1);names.setCellValue(attached.stream().map(ImportReceiptLinks.Picture::label).collect(java.util.stream.Collectors.joining("\n")));
            names.setCellStyle(style);
            double slot=320.0/attached.size();
            for(int j=0;j<attached.size();j++) {
                var receipt=attached.get(j);var image=javax.imageio.ImageIO.read(new ByteArrayInputStream(receipt.bytes()));
                if(image==null)throw new IOException("연결 영수증 이미지를 읽지 못했습니다: "+receipt.label());
                double scale=Math.min((slot-8)/image.getWidth(),400.0/image.getHeight());
                int width=Math.max(1,(int)(image.getWidth()*scale)),height=Math.max(1,(int)(image.getHeight()*scale));image.flush();
                Integer picture=cached.get(receipt.key());
                if(picture==null){picture=book.addPicture(receipt.bytes(),Workbook.PICTURE_TYPE_PNG);cached.put(receipt.key(),picture);}
                var anchor=book.getCreationHelper().createClientAnchor();
                anchor.setCol1(column);anchor.setCol2(column);anchor.setRow1(detailIndex);anchor.setRow2(detailIndex);
                int x=(int)(j*slot)+4;
                anchor.setDx1(org.apache.poi.util.Units.pixelToEMU(x));anchor.setDx2(org.apache.poi.util.Units.pixelToEMU(x+width));
                anchor.setDy1(org.apache.poi.util.Units.pixelToEMU(8));anchor.setDy2(org.apache.poi.util.Units.pixelToEMU(8+height));
                anchor.setAnchorType(ClientAnchor.AnchorType.MOVE_AND_RESIZE);drawing.createPicture(anchor,picture);
            }
        }
    }
    private static void write(Workbook book, String name, String[] headings, List<Object[]> values) {
        var sheet = book.createSheet(name);
        var header = book.createCellStyle(); var font = book.createFont(); font.setBold(true); header.setFont(font);
        header.setFillForegroundColor(IndexedColors.LIGHT_CORNFLOWER_BLUE.getIndex()); header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        var numeric = book.createCellStyle(); numeric.setDataFormat(book.createDataFormat().getFormat("#,##0;[Red]-#,##0"));
        var wrap = book.createCellStyle(); wrap.setWrapText(true); wrap.setVerticalAlignment(VerticalAlignment.TOP);
        var first = sheet.createRow(0); first.setHeightInPoints(28);
        for (int i = 0; i < headings.length; i++) {
            first.createCell(i).setCellValue(headings[i]); first.getCell(i).setCellStyle(header);
            sheet.setColumnWidth(i, (headings[i].contains("안내") || headings[i].contains("확인사항") || headings[i].equals("내용") || headings[i].equals("산정 범위 / 안내") || headings[i].equals("검토 사유") ? 65 : 24) * 256);
        }
        int index = 1;
        for (var value : values) {
            var row = sheet.createRow(index++); row.setHeightInPoints(36);
            for (int i = 0; i < value.length; i++) {
                var cell = row.createCell(i);
                if (value[i] instanceof Number number) { cell.setCellValue(number.doubleValue()); cell.setCellStyle(numeric); }
                else { cell.setCellValue(value[i] == null ? "" : value[i].toString()); cell.setCellStyle(wrap); }
            }
        }
        sheet.createFreezePane(name.equals("통합내역") ? 3 : name.equals("검토내역") ? 4 : 0, 1);
        sheet.setAutoFilter(new CellRangeAddress(0, Math.max(0, index - 1), 0, headings.length - 1));
    }
}
