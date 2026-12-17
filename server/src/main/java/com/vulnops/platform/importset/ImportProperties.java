package com.vulnops.platform.importset;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 데이터 가져오기 상한 (P-14 §4). 운영자 설정이며 테넌트가 바꿀 수 없다. 파일 크기는 nginx의 {@code client_max_body_size}보다 클 수
 * 없다.
 *
 * @param maxRows {@code split_column}으로 나눈 뒤의 행 수
 * @param maxTotalMb 임시 행(JSON)을 모두 더한 크기. 부모 요소의 값과 나눈 행은 값을 복사하므로 작은 파일도 크게 불어날 수 있다
 * @param concurrentUploads 서버 전체에서 동시에 받는 파일 수
 * @param uploadTimeout 본문을 받는 최대 시간. 느린 전송이 업로드 자리를 계속 차지하지 못하게 한다
 */
@ConfigurationProperties("vulnops.import")
public record ImportProperties(
    @DefaultValue("25") int maxFileMb,
    @DefaultValue("50000") int maxRows,
    @DefaultValue("200") int maxColumns,
    @DefaultValue("64") int maxValueKb,
    @DefaultValue("100") int maxTotalMb,
    @DefaultValue("2") int concurrentUploads,
    @DefaultValue("2m") Duration uploadTimeout) {}
