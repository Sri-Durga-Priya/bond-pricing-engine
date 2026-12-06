package com.yubi.bondengine.domain.schedule;

import com.yubi.bondengine.domain.model.CashFlow;
import com.yubi.bondengine.domain.model.ErrorCode;
import java.util.List;

/** Sealed result for schedule generation so bad schedules return typed errors without throwing. */
public sealed interface ScheduleResult permits ScheduleResult.Ok, ScheduleResult.Err {

  record Ok(List<CashFlow> cashFlows) implements ScheduleResult {}

  record Err(ErrorCode errorCode, String detail) implements ScheduleResult {}
}
