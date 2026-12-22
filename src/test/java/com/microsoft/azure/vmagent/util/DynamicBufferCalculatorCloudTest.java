package com.microsoft.azure.vmagent.util;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.microsoft.azure.vmagent.AzureVMAgent;
import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.AzureVMComputer;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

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

    @Test
    void onlyBusyAgentsOfTheCloudCount(@SuppressWarnings("unused") JenkinsRule j) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("pool", null, null, null, null);

        DynamicBufferCalculator.BufferMetrics metrics = DynamicBufferCalculator.calculateBufferMetrics("azure",
                template, busy("azure", template), busy("other", template), busy("other", template));

        assertThat(metrics.busyMachines(), is(1));
    }
}
