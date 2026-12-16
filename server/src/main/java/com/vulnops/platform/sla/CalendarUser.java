package com.vulnops.platform.sla;

import com.vulnops.tenant.TenantKey;

/** 업무 시간표를 이름으로 쓰는 쪽 (P-16 §8). 쓰는 동안 시간표를 지울 수 없다. */
public interface CalendarUser {

  boolean uses(TenantKey tenant, String calendar);
}
