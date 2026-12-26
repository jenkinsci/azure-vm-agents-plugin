package com.microsoft.azure.vmagent.util;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.mockito.MockedStatic;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.microsoft.azure.vmagent.AzureVMAgent;
import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.AzureVMComputer;

import hudson.model.Label;
import hudson.model.Node;
import hudson.model.Queue;
import jenkins.model.Jenkins;

@WithJenkins
class DynamicBufferCalculatorCloudTest {

    private static AzureVMComputer busy(String cloudName, AzureVMAgentTemplate template) {
        AzureVMComputer computer = mock(AzureVMComputer.class);
        AzureVMAgent agent = mock(AzureVMAgent.class);
        when(computer.getNode()).thenReturn(agent);
        when(computer.isIdle()).thenReturn(false);
        when(agent.getCloudName()).thenReturn(cloudName);
        when(agent.getTemplate()).thenReturn(template);
        return computer;
    }

    private static int countQueuedItems(AzureVMAgentTemplate template, Label itemLabel) {
        Queue queue = mock(Queue.class);
        Queue.BuildableItem item = mock(Queue.BuildableItem.class);
        Jenkins mockedInstance = mock(Jenkins.class);

        when(queue.getItems()).thenReturn(new Queue.Item[] {item});
        when(item.getAssignedLabel()).thenReturn(itemLabel);
        when(mockedInstance.getQueue()).thenReturn(queue);

        try (MockedStatic<Jenkins> mockedJenkins = mockStatic(Jenkins.class)) {
            mockedJenkins.when(Jenkins::get).thenReturn(mockedInstance);
            return DynamicBufferCalculator.countQueuedItemsForTemplate(template);
        }
    }

    @Test
    void onlyBusyAgentsOfTheCloudCount(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("pool", null, null, null, null);

        DynamicBufferCalculator.BufferMetrics metrics = DynamicBufferCalculator.calculateBufferMetrics("azure",
                template, busy("azure", template), busy("other", template), busy("other", template));

        assertThat(metrics.busyMachines(), is(1));
    }

    @Test
    void exclusiveTemplateDoesNotCountUnlabelledJobs(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("pool", null, null, null, null);
        template.setLabels("linux");
        template.setUsageMode(Node.Mode.EXCLUSIVE);

        assertThat(countQueuedItems(template, null), is(0));
    }

        @Test
        void normalTemplateCountsUnlabelledJobs(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("pool", null, null, null, null);
        template.setLabels("linux");
        template.setUsageMode(Node.Mode.NORMAL);

        assertThat(countQueuedItems(template, null), is(1));
    }
     @Test
     void matchingLabelIsCounted(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("pool", null, null, null, null);
        template.setLabels("linux");

        assertThat(countQueuedItems(template, Label.get("linux")), is(1));
    }

    @Test
    void partialLabelMatchIsNotCounted(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("pool", null, null, null, null);
        template.setLabels("linux");

        assertThat(countQueuedItems(template, Label.get("lin")), is(0));
    }

    @Test
    void combinedLabelExpressionMatchesTemplate(@SuppressWarnings("unused") JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("pool", null, null, null, null);
        template.setLabels("linux docker");

        Label expression = Label.parseExpression("linux && docker");

        assertThat(countQueuedItems(template, expression), is(1));
    }
}
