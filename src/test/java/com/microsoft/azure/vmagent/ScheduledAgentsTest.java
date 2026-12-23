package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.microsoft.azure.vmagent.schedule.AgentSchedule;
import com.microsoft.azure.vmagent.util.ExecutionEngine;
import hudson.slaves.OfflineCause;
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
    void poolIsToppedUpToItsSizeInUsableAgents(JenkinsRule j) {
        // agents that are retiring, stopped, offline or of another cloud are not counted, see countAgents and isUsable
        AzureVMAgentTemplate template = template(
                withSchedules(new AzureVMCloudPoolRetentionStrategy(0, 3), open(5)), j);
        AzureVMMaintainPoolTask task = task();
        doReturn(2).when(task).countUsableAgents(any(), eq(template));

        task.execute(null);

        verify(task).provisionNodes(any(), eq(template), eq(3));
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
        // not added to Jenkins, where the verification task would mark the template failed as the cloud is not set up
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("scheduled", null, null, null, null);
        template.setRetentionStrategy(withSchedules(new AzureVMCloudOnceRetentionStrategy(), open(5)));
        AzureVMCloud cloud = spy(new AzureVMCloud("azure", null, null));
        cloud.setVmTemplates(List.of(template));
        template.retrieveTemplateProvisionStrategy().success();
        template.setMaxVirtualMachinesLimit(4);
        doNothing().when(cloud).doProvision(anyInt(), anyList(), any(), anyBoolean());
        cloud.setMaxVirtualMachinesLimit(10);
        // other templates use 7 of the 10 virtual machines of the cloud
        cloud.setCurrentVirtualMachineCount(Map.of("other", 7));

        new AzureVMMaintainPoolTask().provisionNodes(cloud, template, 5);

        verify(cloud).doProvision(eq(3), anyList(), eq(template), eq(true));
    }

    @Test
    void nothingIsProvisionedWhileAzureHasNoCapacity(JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("scheduled", null, null, null, null);
        AzureVMCloud cloud = spy(new AzureVMCloud("azure", null, null));
        cloud.setVmTemplates(List.of(template));
        template.retrieveTemplateProvisionStrategy().success();
        template.retrieveTemplateProvisionStrategy().noCapacity();

        new AzureVMMaintainPoolTask().provisionNodes(cloud, template, 2);

        verify(cloud, never()).doProvision(anyInt(), anyList(), any(), anyBoolean());
    }

    @Test
    void noStoppedAgentIsStartedWhileAzureHasNoCapacity(JenkinsRule j) {
        AzureVMAgentTemplate template = template(withSchedules(new AzureVMCloudRetensionStrategy(30), open(3)), j);
        template.retrieveTemplateProvisionStrategy().noCapacity();
        AzureVMMaintainPoolTask task = task();

        task.execute(null);

        // the template is left before stopped agents are started again or new ones are created
        verify(task, never()).provisionNodes(any(), any(), anyInt());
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
        when(agent.getCloudName()).thenReturn("azure");
        return computer;
    }

    private static AzureVMComputer agentComputer(String cloudName, AzureVMAgentTemplate template) {
        AzureVMComputer computer = mock(AzureVMComputer.class);
        AzureVMAgent agent = mock(AzureVMAgent.class);
        when(computer.getNode()).thenReturn(agent);
        when(computer.isAcceptingTasks()).thenReturn(true);
        when(agent.getNodeName()).thenReturn(cloudName + "-agent");
        when(agent.getCloudName()).thenReturn(cloudName);
        when(agent.getTemplate()).thenReturn(template);
        return computer;
    }

    @Test
    void onlyAgentsOfTheCloudAreCounted(JenkinsRule j) {
        // the template of an agent has no cloud after a restart
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("scheduled", null, null, null, null);
        AzureVMComputer[] computers = {agentComputer("azure", template), agentComputer("other", template)};

        assertThat(AzureVMCloudBaseRetentionStrategy.countAgents("azure", template, c -> true, computers), is(1));
    }

    @Test
    void agentsTakenOfflineByAUserAreNotUsable(JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("scheduled", null, null, null, null);
        AzureVMComputer computer = agentComputer("azure", template);
        assertThat(AzureVMCloudBaseRetentionStrategy.isUsable(computer), is(true));

        when(computer.isOffline()).thenReturn(true);
        when(computer.getOfflineCause()).thenReturn(new OfflineCause.UserCause(null, "maintenance"));
        assertThat(AzureVMCloudBaseRetentionStrategy.isUsable(computer), is(false));
    }

    @Test
    void stoppedAgentsCountOnlyWhileStarting(JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("scheduled", null, null, null, null);
        AzureVMComputer computer = agentComputer("azure", template);
        when(computer.isOffline()).thenReturn(true);
        when(computer.getNode().isEligibleForReuse()).thenReturn(true);
        assertThat(AzureVMCloudBaseRetentionStrategy.isUsable(computer), is(false));

        AzureVMCloud.STARTING_AGENTS.add("azure-agent");
        try {
            assertThat(AzureVMCloudBaseRetentionStrategy.isUsable(computer), is(true));
        } finally {
            AzureVMCloud.STARTING_AGENTS.remove("azure-agent");
        }
    }

    @Test
    void schedulesOnlyStartAgentsThatCountTowardsThem(JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("scheduled", null, null, null, null);
        AzureVMAgent agent = agentComputer("azure", template).getNode();
        when(agent.getRetentionStrategy()).thenReturn(new AzureVMCloudRetensionStrategy(1));

        assertThat(AzureVMMaintainPoolTask.countsTowardsMinimum("azure", template, false, agent), is(true));
        assertThat(AzureVMMaintainPoolTask.countsTowardsMinimum("other", template, false, agent), is(false));
        // an agent created with the idle strategy before the template changed to the once strategy
        assertThat(AzureVMMaintainPoolTask.countsTowardsMinimum("azure", template, true, agent), is(false));
        AzureVMAgentTemplate otherTemplate = new AzureVMAgentTemplate("other", null, null, null, null);
        assertThat(AzureVMMaintainPoolTask.countsTowardsMinimum("azure", otherTemplate, false, agent), is(false));
    }
}
