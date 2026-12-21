package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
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
import java.util.Map;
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
    void onceTemplateGetsSpareAgents(JenkinsRule j) {
        AzureVMAgentTemplate template = template(
                withSchedules(new AzureVMCloudOnceRetentionStrategy(), open(3)), j);
        AzureVMMaintainPoolTask task = task();

        task.execute(null);

        verify(task).provisionNodes(any(), eq(template), eq(3));
    }

    @Test
    void scheduledAgentsStayWithinTheLimitsOfTheTemplateAndCloud(JenkinsRule j) {
        AzureVMAgentTemplate template = template(
                withSchedules(new AzureVMCloudOnceRetentionStrategy(), open(5)), j);
        template.retrieveTemplateProvisionStrategy().success();
        template.setMaxVirtualMachinesLimit(4);
        AzureVMCloud cloud = spy(template.retrieveAzureCloudReference());
        doNothing().when(cloud).doProvision(anyInt(), anyList(), any(), anyBoolean());
        cloud.setMaxVirtualMachinesLimit(10);
        // other templates use 7 of the 10 virtual machines of the cloud
        cloud.setCurrentVirtualMachineCount(Map.of("other", 7));

        new AzureVMMaintainPoolTask().provisionNodes(cloud, template, 5);

        verify(cloud).doProvision(eq(3), anyList(), eq(template), eq(true));
    }

    @Test
    void nothingIsProvisionedWhileQuietingDown(JenkinsRule j) throws Exception {
        template(withSchedules(new AzureVMCloudRetensionStrategy(30), open(3)), j);
        j.jenkins.doQuietDown();
        AzureVMMaintainPoolTask task = task();

        task.execute(null);

        verify(task, never()).provisionNodes(any(), any(), anyInt());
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
        // the schedules configured now apply, not the ones the agent was created with
        AzureVMAgentTemplate template = template(
                withSchedules(new AzureVMCloudRetensionStrategy(1), open(1)), j);
        AzureVMCloudRetensionStrategy saved = withSchedules(new AzureVMCloudRetensionStrategy(1), closed(1));
        ExecutionEngine engine = mock(ExecutionEngine.class);
        saved.check(idleComputer(template), engine);
        verify(engine, never()).executeAsync(any(), any());

        template.setRetentionStrategy(withSchedules(new AzureVMCloudRetensionStrategy(1), closed(1)));
        AzureVMComputer computer = idleComputer(template);
        new AzureVMCloudRetensionStrategy(1).check(computer, engine);
        verify(engine).executeAsync(any(), any());
    }

    @Test
    void agentsOfRemovedTemplatesAreNotKept(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template(
                withSchedules(new AzureVMCloudRetensionStrategy(1), open(1)), j);
        template.retrieveAzureCloudReference().setVmTemplates(List.of());
        ExecutionEngine engine = mock(ExecutionEngine.class);

        withSchedules(new AzureVMCloudRetensionStrategy(1), open(1)).check(idleComputer(template), engine);

        verify(engine).executeAsync(any(), any());
    }

    private static AzureVMComputer idleComputer(AzureVMAgentTemplate template) {
        AzureVMComputer computer = mock(AzureVMComputer.class);
        AzureVMAgent agent = mock(AzureVMAgent.class);
        when(computer.isIdle()).thenReturn(true);
        when(computer.isOnline()).thenReturn(true);
        when(computer.getIdleStartMilliseconds()).thenReturn(0L);
        when(computer.getNode()).thenReturn(agent);
        when(agent.getTemplate()).thenReturn(template);
        when(agent.getCloud()).thenReturn(template.retrieveAzureCloudReference());
        return computer;
    }
}
