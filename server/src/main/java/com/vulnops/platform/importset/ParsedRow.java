package com.vulnops.platform.importset;

import com.vulnops.common.Msg;

/**
 * 임시 행 하나.
 *
 * @param number 원본에서 몇 번째 행인지 (1부터, CSV는 머리글 제외). 나눈 행은 같은 번호를 가진다
 * @param json 컬럼 이름 → 문자열 (UTF-8 JSON)
 * @param error 이 행만 처리할 수 없는 이유, 없으면 null
 */
record ParsedRow(int number, byte[] json, Msg error) {}
