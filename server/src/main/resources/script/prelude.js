// P-06 서버 스크립트 API (docs/platform/server-script-api.md). 실행 Context마다 한 번 평가된다.
// vo = HostBridge (@HostAccess.Export 메서드만). 전역에는 Record, gs, include만 남기고 vo 자체는 노출하지 않는다.
(function (vo) {
  'use strict';

  const HANDLE = Symbol('handle');

  function handleOf(value) {
    return value !== null && typeof value === 'object' && value[HANDLE] ? value[HANDLE] : null;
  }

  // Record 객체를 값으로 넘기면 sys_id (참조 필드 설정용)
  function plain(value) {
    const h = handleOf(value);
    return h ? h.getUniqueValue() : value;
  }

  class Record {
    constructor(table) {
      const h = table !== null && typeof table === 'object' && table.__fromHost ? table.__fromHost : vo.newRecord(String(table));
      Object.defineProperty(this, HANDLE, { value: h });
    }

    static get(table, sysId) {
      const r = new Record(table);
      return r.get(sysId) ? r : null;
    }

    addQuery(field, op, value) {
      if (arguments.length < 3) {
        value = op;
        op = '=';
      }
      this[HANDLE].addQuery(String(field), String(op), plain(value), false);
      return this;
    }

    addOrCondition(field, op, value) {
      if (arguments.length < 3) {
        value = op;
        op = '=';
      }
      this[HANDLE].addQuery(String(field), String(op), plain(value), true);
      return this;
    }

    addEncodedQuery(query) {
      this[HANDLE].addEncodedQuery(String(query));
      return this;
    }

    orderBy(field) {
      this[HANDLE].orderBy(String(field), false);
      return this;
    }

    orderByDesc(field) {
      this[HANDLE].orderBy(String(field), true);
      return this;
    }

    setLimit(n) {
      this[HANDLE].setLimit(Number(n));
      return this;
    }

    setOffset(n) {
      this[HANDLE].setOffset(Number(n));
      return this;
    }

    query() {
      this[HANDLE].query();
    }

    next() {
      return this[HANDLE].next();
    }

    hasNext() {
      return this[HANDLE].hasNext();
    }

    getRowCount() {
      return this[HANDLE].getRowCount();
    }

    get(sysId) {
      return this[HANDLE].get(String(sysId));
    }

    getValue(field) {
      return this[HANDLE].getValue(String(field));
    }

    setValue(field, value) {
      this[HANDLE].setValue(String(field), plain(value));
    }

    getDisplayValue(field) {
      return this[HANDLE].getDisplayValue(String(field));
    }

    getRef(field) {
      const h = this[HANDLE].getRef(String(field));
      return h ? wrap(h) : null;
    }

    insert() {
      return this[HANDLE].insert();
    }

    update() {
      return this[HANDLE].update();
    }

    deleteRecord() {
      this[HANDLE].deleteRecord();
    }

    isNewRecord() {
      return this[HANDLE].isNewRecord();
    }

    isValidRecord() {
      return this[HANDLE].isValidRecord();
    }

    changes(field) {
      return this[HANDLE].changes(field === undefined ? null : String(field));
    }

    changesTo(field, value) {
      return this[HANDLE].changesTo(String(field), plain(value));
    }

    getUniqueValue() {
      return this[HANDLE].getUniqueValue();
    }

    getTableName() {
      return this[HANDLE].getTableName();
    }

    getEncodedQuery() {
      return this[HANDLE].getEncodedQuery();
    }

    setAbortAction(abort) {
      this[HANDLE].setAbortAction(abort === undefined ? true : Boolean(abort));
    }

    setWorkflow() {
      throw new Error('setWorkflow is not supported (Business Rules cannot be bypassed)');
    }
  }

  function wrap(h) {
    return h ? new Record({ __fromHost: h }) : null;
  }

  function text(args) {
    return Array.prototype.map.call(args, (a) => (typeof a === 'string' ? a : JSON.stringify(a))).join(' ');
  }

  const gs = Object.freeze({
    info: function () { vo.log('info', text(arguments)); },
    warn: function () { vo.log('warn', text(arguments)); },
    error: function () { vo.log('error', text(arguments)); },
    debug: function () { vo.log('debug', text(arguments)); },
    getUserID: () => vo.userId(),
    getUserName: () => vo.userName(),
    hasRole: (role) => vo.hasRole(String(role)),
    getProperty: (name, defaultValue) => {
      const v = vo.getProperty(String(name));
      return v === null || v === undefined ? (defaultValue === undefined ? null : defaultValue) : v;
    },
    // args: 배열 또는 값 하나. {0}, {1} 자리에 들어간다
    getMessage: (key, args) => {
      const list = args === undefined || args === null ? [] : Array.isArray(args) ? args : [args];
      return vo.getMessage(String(key), JSON.stringify(list.map((a) => str(a))));
    },
    // 등록된 이벤트를 발생시킨다. record는 Record 객체 또는 null
    eventQueue: (name, record, parm1, parm2) => {
      const h = handleOf(record);
      if (record !== null && record !== undefined && !h) throw new Error('eventQueue: record must be a Record or null');
      const parm = (v) => (v === undefined || v === null ? null : String(plain(v)));
      vo.eventQueue(String(name), h, parm(parm1), parm(parm2));
    },
    // 수동·API 트리거 워크플로우 시작. record는 Record 객체 또는 null, inputs는 입력 변수 객체. 실행 sys_id를 돌려준다
    startWorkflow: (name, record, inputs) => {
      const h = handleOf(record);
      if (record !== null && record !== undefined && !h) throw new Error('startWorkflow: record must be a Record or null');
      return vo.startWorkflow(String(name), h, JSON.stringify(plainDeep(inputs === undefined || inputs === null ? {} : inputs)));
    },
    nowDateTime: () => vo.nowDateTime(),
    addErrorMessage: (message) => vo.addErrorMessage(String(message)),
  });

  function include(name) {
    return vo.include(String(name));
  }

  // Outbound REST (P-10 §6.6). 요청 값은 문자열로 모아 execute()에서 한 번에 넘긴다. 자격증명은 플랫폼이 붙인다
  class RestResponse {
    constructor(h) {
      Object.defineProperty(this, HANDLE, { value: h });
      Object.freeze(this);
    }
    getStatusCode() { return this[HANDLE].status(); }
    getBody() { return this[HANDLE].body(); }
    getHeader(name) { return this[HANDLE].header(String(name)); }
    haveError() { return this[HANDLE].haveError(); }
    getErrorCode() { return this[HANDLE].errorCode(); }
    getErrorMessage() { return this[HANDLE].errorMessage(); }
  }

  const REST_STATE = Symbol('rest');

  function str(v) {
    return v === undefined || v === null ? '' : String(plain(v));
  }

  class RestMessage {
    constructor(api, fn) {
      Object.defineProperty(this, REST_STATE, {
        value: { api: String(api), fn: String(fn), params: {}, query: {}, headers: {}, body: null },
      });
    }
    setParam(name, value) { this[REST_STATE].params[String(name)] = str(value); return this; }
    setStringParameter(name, value) { return this.setParam(name, value); }
    setQueryParameter(name, value) { this[REST_STATE].query[String(name)] = str(value); return this; }
    setRequestHeader(name, value) { this[REST_STATE].headers[String(name)] = str(value); return this; }
    setRequestBody(body) {
      this[REST_STATE].body = typeof body === 'string' ? body : JSON.stringify(plainDeep(body));
      return this;
    }
    execute() {
      const s = this[REST_STATE];
      const req = JSON.stringify({ params: s.params, query: s.query, headers: s.headers, body: s.body });
      return new RestResponse(vo.executeRest(s.api, s.fn, req));
    }
  }

  Object.defineProperty(globalThis, 'Record', { value: Record, writable: false, configurable: false });
  Object.defineProperty(globalThis, 'gs', { value: gs, writable: false, configurable: false });
  Object.defineProperty(globalThis, 'include', { value: include, writable: false, configurable: false });
  Object.defineProperty(globalThis, 'RestMessage', { value: RestMessage, writable: false, configurable: false });

  function deepFreeze(v) {
    if (v !== null && typeof v === 'object') {
      Object.values(v).forEach(deepFreeze);
      Object.freeze(v);
    }
    return v;
  }

  // Scripted REST (P-10 §3.3): request는 JSON에서 만든 순수 JS 값(동결), response는 호스트 핸들의 Export 메서드만 감싼다
  function restArgs(requestJson, h) {
    const request = deepFreeze(JSON.parse(requestJson));
    const response = Object.freeze({
      setStatus: (code) => h.setStatus(Number(code)),
      setHeader: (name, value) => h.setHeader(String(name), String(value)),
      setBody: (value) => h.setBodyJson(value === undefined ? null : JSON.stringify(plainDeep(value))),
      setError: (status, detail) => h.setError(Number(status), detail === undefined || detail === null ? '' : String(detail)),
    });
    return Object.freeze({ request: request, response: response });
  }

  // 응답 본문 안의 Record 객체는 sys_id로
  function plainDeep(value) {
    if (handleOf(value)) return plain(value);
    if (Array.isArray(value)) return value.map(plainDeep);
    if (value !== null && typeof value === 'object') {
      const out = {};
      Object.keys(value).forEach((k) => { out[k] = plainDeep(value[k]); });
      return out;
    }
    return value;
  }

  return Object.freeze({
    wrap: wrap,
    restArgs: restArgs,
    newObject: () => ({}),
    stringify: (v) => (v === undefined ? null : JSON.stringify(v)),
    parse: (s) => JSON.parse(s),
    frozen: (s) => deepFreeze(JSON.parse(s)),
  });
});
