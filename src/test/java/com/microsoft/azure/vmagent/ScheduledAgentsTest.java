package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.microsoft.azure.vmagent.schedule.AgentSchedule;
import com.microsoft.azure.vmagent.util.ExecutionEngine;
import hudson.slaves.RetentionStrategy;
import java.time.DayOfWeek;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class ScheduledAgentsTest {

    private static AgentSchedule open(int minimum) {
        return new AgentSchedule(minimum, null, null);
    }

    private static AgentSchedule closed(int minimum) {
        // a day other than today
        AgentSchedule schedule = new AgentSchedule(minimum, null, null);
        DayOfWeek tomorrow = ZonedDateTime.now().getDayOfWeek().plus(1);
        schedule.setDays(tomorrow.name());
        return schedule;
    }

    private static <T extends AzureVMCloudBaseRetentionStrategy> T withSchedules(T strategy,
                                                                                  AgentSchedule... schedules) {
        strategy.setSchedules(List.of(schedules));
        return strategy;
    }

    private static AzureVMAgentTemplate template(RetentionStrategy<?> strategy, JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("scheduled", null, null, null, null);
        template.setLabels("linux");
        template.setRetentionStrategy(strategy);
        AzureVMCloud cloud = new AzureVMCloud("azure", null, null);
        cloud.setVmTemplates(List.of(template));
        j.jenkins.clouds.add(cloud);
        return template;
    }

    private static AzureVMMaintainPoolTask task() {
        AzureVMMaintainPoolTask task = spy(new AzureVMMaintainPoolTask());
        doNothing().when(task).provisionNodes(any(), any(), anyInt());
        return task;
    }

    @Test
    void scheduleRaisesThePoolSize(JenkinsRule j) {
        AzureVMCloudPoolRetentionStrategy pool = withSchedules(new AzureVMCloudPoolRetentionStrategy(0, 1),
                open(4), closed(10));
        assertThat(pool.getScheduledPoolSize(), is(4));
        assertThat(pool.calculateEffectivePoolSize(0, 0), is(4));
        pool.setDynamicBufferEnabled(true);
        pool.setMinimumBuffer(2);
        assertThat(pool.calculateEffectivePoolSize(0, 0), is(6));

        AzureVMCloudPoolRetentionStrategy larger = withSchedules(new AzureVMCloudPoolRetentionStrategy(0, 5),
                open(4));
        assertThat(larger.getScheduledPoolSize(), is(5));
    }

    @Test
    void idleTemplateGetsAgentsForAnOpenSchedule(JenkinsRule j) {
        AzureVMAgentTemplate template = template(
                withSchedules(new AzureVMCloudRetensionStrategy(30), open(3), closed(8)), j);
        AzureVMMaintainPoolTask task = task();

        task.execute(null);

        verify(task).provisionNodes(any(), eq(template), eq(3));
    }

    @Test
    void onceTemplateGetsSpareAgentsUpToTheMaximum(JenkinsRule j) {
        AzureVMAgentTemplate template = template(
                withSchedules(new AzureVMCloudOnceRetentionStrategy(), open(3)), j);
        template.setMaxVirtualMachinesLimit(2);
        AzureVMMaintainPoolTask task = task();

        task.execute(null);

        verify(task).provisionNodes(any(), eq(template), eq(2));
    }

    @Test
    void noAgentsWhileTheScheduleIsClosed(JenkinsRule j) {
        template(withSchedules(new AzureVMCloudRetensionStrategy(30), closed(3)), j);
        template(new AzureVMCloudRetensionStrategy(30), j);
        AzureVMMaintainPoolTask task = task();

        task.execute(null);

        verify(task, never()).provisionNodes(any(), any(), anyInt());
    }

    @Test
    void idleAgentsAreKeptForAnOpenSchedule(JenkinsRule j) throws Exception {
        AzureVMCloudRetensionStrategy kept = withSchedules(new AzureVMCloudRetensionStrategy(1), open(1));
        ExecutionEngine engine = mock(ExecutionEngine.class);
        kept.check(idleComputer(), engine);
        verify(engine, never()).executeAsync(any(), any());

        AzureVMCloudRetensionStrategy closed = withSchedules(new AzureVMCloudRetensionStrategy(1), closed(1));
        closed.check(idleComputer(), engine);
        verify(engine).executeAsync(any(), any());
    }

    private static AzureVMComputer idleComputer() {
        AzureVMComputer computer = mock(AzureVMComputer.class);
        AzureVMAgent agent = mock(AzureVMAgent.class);
        when(computer.isIdle()).thenReturn(true);
        when(computer.isOnline()).thenReturn(true);
        when(computer.getIdleStartMilliseconds()).thenReturn(0L);
        when(computer.getNode()).thenReturn(agent);
        when(agent.getTemplate()).thenReturn(new AzureVMAgentTemplate("scheduled", null, null, null, null));
        return computer;
    }
}
