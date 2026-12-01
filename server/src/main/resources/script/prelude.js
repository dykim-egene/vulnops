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
      throw new Error('setWorkflow는 지원하지 않습니다 (Business Rule 우회 금지)');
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
    nowDateTime: () => vo.nowDateTime(),
    addErrorMessage: (message) => vo.addErrorMessage(String(message)),
  });

  function include(name) {
    return vo.include(String(name));
  }

  Object.defineProperty(globalThis, 'Record', { value: Record, writable: false, configurable: false });
  Object.defineProperty(globalThis, 'gs', { value: gs, writable: false, configurable: false });
  Object.defineProperty(globalThis, 'include', { value: include, writable: false, configurable: false });

  return Object.freeze({
    wrap: wrap,
    newObject: () => ({}),
    stringify: (v) => (v === undefined ? null : JSON.stringify(v)),
    parse: (s) => JSON.parse(s),
  });
});
