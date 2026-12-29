package com.lingsql.employee;

import com.lingsql.employee.entity.DigitalEmployee;
import com.lingsql.employee.repository.DigitalEmployeeRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.LocalDateTime;
import java.util.List;

class DigitalEmployeeSchedulerTest {

    @Test
    void shouldDispatchDueScheduledEmployeeAfterClaimingSlot() {
        DigitalEmployeeRepository repository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeService service = Mockito.mock(DigitalEmployeeService.class);
        DigitalEmployeeRunRecorder recorder = Mockito.mock(DigitalEmployeeRunRecorder.class);
        DigitalEmployeeScheduler scheduler = new DigitalEmployeeScheduler(repository, service, recorder);

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(1L);
        employee.setEmployeeName("日报助手");
        employee.setScheduleCron("0 0 9 * * ?");
        employee.setCreateTime(LocalDateTime.of(2026, 4, 13, 8, 0, 0));
        employee.setLastScheduleTime(LocalDateTime.of(2026, 4, 13, 9, 0, 0));

        LocalDateTime now = LocalDateTime.of(2026, 4, 14, 9, 0, 5);
        LocalDateTime dueTime = LocalDateTime.of(2026, 4, 14, 9, 0, 0);
        Mockito.when(repository.findByIsDeletedAndStatusAndScheduleEnabled(0, 1, 1))
                .thenReturn(List.of(employee));
        Mockito.when(repository.claimScheduleSlot(1L, dueTime, now)).thenReturn(1);

        scheduler.dispatchDueEmployees(now);

        Mockito.verify(repository).claimScheduleSlot(1L, dueTime, now);
        Mockito.verify(service).runScheduled(1L, dueTime);
    }

    @Test
    void shouldSkipEmployeeWhenAnotherInstanceAlreadyClaimedSlot() {
        DigitalEmployeeRepository repository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeService service = Mockito.mock(DigitalEmployeeService.class);
        DigitalEmployeeRunRecorder recorder = Mockito.mock(DigitalEmployeeRunRecorder.class);
        DigitalEmployeeScheduler scheduler = new DigitalEmployeeScheduler(repository, service, recorder);

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(4L);
        employee.setEmployeeName("多实例抢占测试");
        employee.setScheduleCron("0 0 9 * * ?");
        employee.setCreateTime(LocalDateTime.of(2026, 4, 13, 8, 0, 0));
        employee.setLastScheduleTime(LocalDateTime.of(2026, 4, 13, 9, 0, 0));

        LocalDateTime now = LocalDateTime.of(2026, 4, 14, 9, 0, 5);
        LocalDateTime dueTime = LocalDateTime.of(2026, 4, 14, 9, 0, 0);
        Mockito.when(repository.findByIsDeletedAndStatusAndScheduleEnabled(0, 1, 1))
                .thenReturn(List.of(employee));
        Mockito.when(repository.claimScheduleSlot(4L, dueTime, now)).thenReturn(0);

        scheduler.dispatchDueEmployees(now);

        Mockito.verify(service, Mockito.never()).runScheduled(Mockito.anyLong(), Mockito.any());
        Mockito.verifyNoInteractions(recorder);
    }

    @Test
    void shouldSkipEmployeeWhenNextExecutionIsNotDue() {
        DigitalEmployeeRepository repository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeService service = Mockito.mock(DigitalEmployeeService.class);
        DigitalEmployeeRunRecorder recorder = Mockito.mock(DigitalEmployeeRunRecorder.class);
        DigitalEmployeeScheduler scheduler = new DigitalEmployeeScheduler(repository, service, recorder);

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(2L);
        employee.setEmployeeName("日报助手");
        employee.setScheduleCron("0 0 9 * * ?");
        employee.setCreateTime(LocalDateTime.of(2026, 4, 14, 8, 0, 0));
        employee.setLastScheduleTime(LocalDateTime.of(2026, 4, 14, 9, 0, 0));

        Mockito.when(repository.findByIsDeletedAndStatusAndScheduleEnabled(0, 1, 1))
                .thenReturn(List.of(employee));

        scheduler.dispatchDueEmployees(LocalDateTime.of(2026, 4, 14, 9, 30, 0));

        Mockito.verify(repository, Mockito.never()).claimScheduleSlot(Mockito.anyLong(), Mockito.any(), Mockito.any());
        Mockito.verify(service, Mockito.never()).runScheduled(Mockito.anyLong(), Mockito.any());
    }

    /**
     * 执行抛异常时，必须把脱敏后的失败原因写进独立事务，确保失败可见。
     */
    @Test
    void shouldRecordFailureWhenScheduledRunThrows() {
        DigitalEmployeeRepository repository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeService service = Mockito.mock(DigitalEmployeeService.class);
        DigitalEmployeeRunRecorder recorder = Mockito.mock(DigitalEmployeeRunRecorder.class);
        DigitalEmployeeScheduler scheduler = new DigitalEmployeeScheduler(repository, service, recorder);

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(3L);
        employee.setEmployeeName("日报助手");
        employee.setScheduleCron("0 0 9 * * ?");
        employee.setCreateTime(LocalDateTime.of(2026, 4, 13, 8, 0, 0));
        employee.setLastScheduleTime(LocalDateTime.of(2026, 4, 13, 9, 0, 0));

        LocalDateTime now = LocalDateTime.of(2026, 4, 14, 9, 0, 5);
        LocalDateTime dueTime = LocalDateTime.of(2026, 4, 14, 9, 0, 0);
        Mockito.when(repository.findByIsDeletedAndStatusAndScheduleEnabled(0, 1, 1))
                .thenReturn(List.of(employee));
        Mockito.when(repository.claimScheduleSlot(3L, dueTime, now)).thenReturn(1);
        IllegalStateException boom = new IllegalStateException("租户数据源配置不存在");
        Mockito.doThrow(boom).when(service).runScheduled(3L, dueTime);

        scheduler.dispatchDueEmployees(now);

        Mockito.verify(recorder).recordScheduledFailureCause(3L, dueTime, boom);
    }
}
