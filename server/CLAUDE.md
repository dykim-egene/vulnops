# Backend (server/) 규칙
<!-- server/ 하위 파일을 읽을 때만 로드. -->

## 패키지 구조
```
com.vulnops
├── common/            # 예외, ErrorCode, 응답, 유틸
├── config/            # Security, DataSource(search_path), Web, OpenAPI
├── tenant/            # 테넌트 컨텍스트, 프로비저너, platform 스키마
└── platform/
    ├── dictionary/    # sys_db_object/sys_dictionary, DDL 생성기
    ├── record/        # RecordService(단일 데이터 경로), SQL 빌더, EncodedQuery 파서
    ├── security/      # 인증, Role, ACL 엔진
    ├── script/        # GraalJS 샌드박스, BR 실행기, Script Include 로더, 노출 API(Record, gs)
    ├── updateset/     # 캡처, Export/Import, Preview, Commit, Package Loader
    ├── rest/          # Table API, Scripted REST 디스패처, Explorer, Outbound
    ├── job/           # 작업 큐: JobQueue(등록), JobWorker(실행), JobHandler(작업 종류), ScheduleService·ScheduleSource(예약 일정 → 큐, 다른 패키지의 일정은 ScheduleSource로)
    ├── event/         # 이벤트: EventService(발생), 스크립트 액션
    ├── mail/          # 메일: EmailService(등록), EmailSendJob·SmtpClient(발송), EmailStore(상태·발송 로그)
    ├── notification/  # 알림: NotificationTrigger(저장 시 조건), NotificationJob·NotificationSender(수신자·내용), NotificationService(called 호출)
    ├── approval/      # 결재: ApprovalService(요청·결정·회수·진행), ApprovalListener(결과 받는 쪽), ApprovalLockHook(결재 중 필드 잠금), ApprovalNotifier·ApprovalNotifyJob(기본 알림, 커밋 후), ApprovalDueJob(기한 지남 알림), ApprovalDelegates(위임 조회·저장 규칙)
    ├── workflow/      # 워크플로우: WorkflowCompiler(정의 해석·게시 전 검사 → Program), WorkflowTrigger(레코드 트리거), WorkflowRuns(실행 시작·취소), WorkflowEngine(작업 큐에서 스텝 실행), WorkflowActions(레코드·스크립트·알림·이벤트·로그·담당자 지정 액션), WorkflowOutbound(REST 스텝: 트랜잭션 밖 호출 작업·needs_check 정리), WorkflowWake(wait 깨우기 작업), WorkflowSchedule(예약 트리거: 일정 제공·회차 작업), WorkflowEvents(이벤트 트리거·이벤트 wait), WorkflowSla(SLA 트리거), WorkflowService(초안·게시·시작·목록·복사·값 목록), WorkflowSimulator(모의 실행, 항상 롤백 — 외부 호출·메일·작업은 `common/DryRun`이 막는다), WorkflowActionService·WorkflowActionController(사용자 정의 액션: 초안·게시·사용처, 시험은 WorkflowSimulator), WorkflowActionWriteHook(사용 중 삭제·이름 변경 금지), WorkflowRunService·WorkflowRunController(실행 상세·재시도·건너뛰기·취소, 조작 기록은 operation 스텝), WorkflowTestService·WorkflowTestController(저장한 시험: 실행·비교, 게시 전 실행), WorkflowLiveTest(실제 실행 시험: 초안 실제 실행, 메일 수신자 바꾸기는 `common/MailRedirect`), WorkflowTasks(작업 목록·가져가기·완료·기한 지남 처리), WorkflowTaskDue(작업 기한 작업), WorkflowAssignment(담당자 지정·할당 규칙), WorkflowApprovals(결재 결과 → 실행 재개), WorkflowProtectHook(보호 필드 409·조건 완료·하위 작업 완료·삭제 시 취소), WorkflowProgress(진행 표시줄·진행 기록·목록의 현재 단계)
    ├── sla/           # SLA: WorkCalendar(업무 시간 계산), SlaTrigger(저장 시 조건 판단 → 작업 등록), SlaEngine(시작·정지·완료·기준점·다시 계산), SlaTimerJob(기준점 시각), SlaReached(기준점에 닿은 뒤 작업 등록)·SlaNotifyJob(알림 메일)·SlaListener(받는 쪽), SlaClock(경과·기한 계산), SlaCalendars(시간표·휴일 달력 읽기), WorkCalendars(다른 기능의 기한을 업무 시간으로 계산)·CalendarUser(시간표를 이름으로 쓰는 쪽), SlaWriteHook(저장 검사·사용 중 삭제 방지), HolidayFile(CSV·iCalendar 해석), HolidayService(휴일 검사·한 번에 저장), SlaRecalculateJob(일괄 다시 계산)
    ├── importset/     # 데이터 가져오기(P-14): ImportParser(형식 선택)·CsvParser·XmlRowParser·JsonRowParser(해석), RowCollector(행 나누기·상한), ImportRowStore(임시 행 묶음 저장·결과), ImportService(업로드·조회·예시 파일 읽기), ImportWriteHook(정의·맵·매핑 검사), TransformMaps(실행할 때 정의 다시 검사 → TransformPlan), TransformEngine(행 하나: 일치·값 변환·스크립트, savepoint), ImportRunService(실행·취소·미리 실행 — 미리 실행은 항상 롤백, 외부 호출은 `DryRun.runBlockingOutbound`가 막는다), ImportBatchJob(50행 묶음 작업, 마지막 묶음이 완료·이벤트, 끝나지 못한 가져오기는 reconcile에서 failed), ImportSets(상태 잠금·건수). 가져오기 저장은 `common/QuietWrites`로 레코드 알림을 억제한다
    ├── ui/            # 폼·리스트 번들, 메뉴, UI 페이지(UiPageService: 내용과 열람 판정, UiPageWriteHook: 저장 검사·페이지 ACL 자동 생성·삭제 — P-20), 브랜딩(BrandingWriteHook: 색·대비 검사·활성 하나, PublicBrandingService: 로그인 전 공개 API·캐시 — P-15 §A), 공개 API 속도 제한(PublicRateLimit)
    ├── portal/        # 포털(P-15 §B·§C): RequestForms(양식·분류·바로가기 읽기, 보이기 판정, 사용자 언어, 관리 화면 미리보기), RequestSubmitService(답 검사 → 제출 스크립트 → 제출자 권한 insert, 한 트랜잭션), MyRequestsService(내 요청·한 건 보기, 양식의 대상 테이블·요청자 필드로 조회), PortalWriteHook(양식·질문·바로가기 저장 검사), PortalController(`/api/v1/portal/**`)
    ├── log/           # 시스템 로그(P-17 §A): ServerErrorHandler(잡지 못한 예외 → 500·syslog), LoginLogWriter(로그인 기록). 요청 ID는 `common/RequestId`(MDC)·`config/RequestIdFilter`, syslog 저장은 `script/SyslogWriter`
    ├── audit/ ...
```
- 앱(`x_*`) 전용 Java 패키지를 만들지 않는다. 앱 로직은 메타데이터와 스크립트로 구현한다. 플랫폼에 기능이 부족하면 플랫폼 기능으로 추가하고 보고한다.

## 데이터 접근
- JPA 사용 금지 (ADR-001). `JdbcClient` 사용.
- 동적 테이블 접근은 `RecordService`만 사용. 다른 계층에서 동적 테이블 SQL 직접 작성 금지.
- SQL 식별자(테이블·컬럼·정렬 필드)는 딕셔너리에 존재하는지 확인 후 인용 처리. 값은 항상 바인딩.
- 코어 `sys_` 테이블 전용 Repository도 내부적으로는 RecordService 쓰기 경로를 통해 저장한다 (Update Set 캡처·감사 누락 방지). 예외: 부트스트랩(Package Loader 초기 단계), 감사/로그 테이블 자체 기록, 작업 큐 상태(`JobStore`)·이벤트 발생 기록·메일과 발송 로그(`EmailStore`)·가져오기 임시 행(`ImportRowStore`)·로그인 기록(`LoginLogWriter`).

## 쓰기 경로 순서 (변경 금지, 바꿀 때는 ADR)
`ACL 검사 → BR before → 딕셔너리 검증(Data Policy) → 저장(sys_mod_count 증가) → sys_audit → Update Set 캡처 → BR after → 쓰기 리스너(알림 조건, 작업 등록만) → (커밋 후) BR async·알림`

## 마이그레이션
- `db/migration/platform/`, `db/migration/tenant/` 분리. 코어 sys_ 테이블 DDL만. 머지된 파일 수정 금지.
- 기본 레코드는 `resources/packages/*.json` (SQL INSERT 금지).

## 코딩 규칙
- DTO는 `record`. 생성자 주입. 트랜잭션은 Service 계층.
- 레코드 값은 내부적으로 `Map<String, Object>` 대신 딕셔너리 타입을 아는 `RecordData` 사용.
- 사용자에게 보이는 문구는 `Msg.of("server.…", 인자)`로 만들고 `messages/en.properties`(영어)와 `lang-ko` 패키지(한국어)에 함께 추가한다. 로그·기동 오류·스크립트 API 예외는 영어 문자열로 쓴다 (P-19, `ServerMessagesTest`가 검사).
- 스크립트에 노출하는 Java 객체는 `platform/script/api/`에만 두고 `@HostAccess.Export` 메서드만 공개.

## 테스트
- Testcontainers(PostgreSQL)만 사용, H2 금지.
- 필수: 테넌트 격리(스키마), ACL(테이블/필드), BR 실행 순서, Update Set 캡처 여부, 스크립트 샌드박스 탈출 시도.
- 스키마-딕셔너리 정합성 테스트: 물리 컬럼과 sys_dictionary가 항상 일치.
