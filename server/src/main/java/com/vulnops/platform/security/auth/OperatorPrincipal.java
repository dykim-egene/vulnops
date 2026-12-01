package com.vulnops.platform.security.auth;

import java.util.UUID;

/** 플랫폼 운영자 요청의 주체 ({@code aud=platform}). 테넌트 데이터에는 접근할 수 없다. */
public record OperatorPrincipal(UUID sysId, String userName) {}
