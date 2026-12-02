# 폼 정의 JSON 레퍼런스

> `sys_ui_form.layout`(json) 형식. ADR-002 / P-08 §5. 검증: `server/src/main/resources/schema/form-definition.schema.json`(JSON Schema 2020-12, M5.1 구현 시 작성) + 서버 추가 검사.
> 레이아웃은 배치만 담는다. 표시/필수/읽기전용 조건은 UI Policy, 동작은 Client Script(별도 레코드).

## 예시
```json
{
  "version": 1,
  "sections": [
    { "id": "main", "title": null, "columns": 2,
      "elements": [
        { "field": "number" }, { "field": "state" },
        { "field": "assigned_to" }, { "type": "spacer" },
        { "field": "short_description", "span": "full" },
        { "type": "annotation", "text": "CVSS는 스캐너 값을 그대로 사용합니다.", "span": "full" }
      ] },
    { "id": "detail", "title": "상세", "columns": 1,
      "elements": [ { "field": "description" } ] }
  ],
  "related_lists": [
    { "table": "x_vuln_finding_asset", "field": "finding", "label": "영향 자산", "view": "" }
  ]
}
```

## 구조
| 경로 | 타입 | 규칙 |
|---|---|---|
| `version` | integer | `1` 고정. 형식이 바뀌면 올리고 서버가 변환 |
| `sections` | array | 1~20개. 순서대로 세로 배치 |
| `sections[].id` | string | `^[a-z][a-z0-9_]{0,39}$`, 폼 안에서 유일 (디자이너 선택·diff 안정성) |
| `sections[].title` | string \| null | 최대 100자, 텍스트로만 렌더링. 첫 섹션은 보통 null |
| `sections[].columns` | 1 \| 2 | 2열은 요소를 행 우선(왼→오)으로 채움. 폭 1024px 미만이면 1열 |
| `sections[].elements` | array | 섹션당 0~100개, 폼 전체 200개 |
| element `{ "field" }` | string | 이 테이블(상속 포함) 딕셔너리 필드. dot-walk 불가. 폼 전체에서 1번만 |
| element `{ "type": "spacer" }` | | 빈 칸 (2열 정렬용) |
| element `{ "type": "annotation", "text" }` | string | 최대 500자 일반 텍스트 (HTML·마크다운 해석 안 함) |
| element `span` | `"full"` | 2열 섹션에서 한 행 전체 차지. 생략 = 한 칸 |
| `related_lists` | array | 0~10개 |
| `related_lists[].table` | string | 딕셔너리에 있는 테이블 |
| `related_lists[].field` | string | `table`의 reference 필드이며 대상이 이 폼 테이블(또는 조상) — 아니면 400 |
| `related_lists[].label` | string \| null | 생략 시 테이블 label |
| `related_lists[].view` | string | 관련 목록 컬럼에 쓸 리스트 뷰. 빈 값 = default |
- `additionalProperties: false` (모든 객체). 알 수 없는 키는 400.

## 서버 검사 (스키마 외)
| 검사 | 오류 |
|---|---|
| 필드가 딕셔너리에 없음 / 중복 / dot-walk | 400 `errors[].field=layout`, `message`에 JSON 경로(`sections[0].elements[3]`) |
| 섹션 id 중복 | 〃 |
| related_lists 참조 관계 불일치 | 〃 |
- 저장 후 딕셔너리에서 필드가 삭제·비활성되면 렌더링 시 건너뛴다 (오류 아님). 디자이너는 경고로 표시하고 저장 시 제거를 제안한다.

## 렌더링에서 결정되는 것 (레이아웃에 넣지 않음)
- 라벨·타입·필수·읽기전용·choice: 딕셔너리 + field ACL + UI Policy
- 자동 레이아웃(레코드가 없을 때): P-08 §5.1
- 히스토리·버전 탭: 폼 번들 `tabs`
