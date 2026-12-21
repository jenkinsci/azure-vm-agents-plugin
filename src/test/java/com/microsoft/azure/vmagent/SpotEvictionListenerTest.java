package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.ParameterValue;
import hudson.model.ParametersAction;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.StringParameterDefinition;
import hudson.model.StringParameterValue;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class SpotEvictionListenerTest {

    @Test
    void evictedAgentIsRemovedAndItsBuildsScheduledAgain(JenkinsRule j) throws Exception {
        FreeStyleProject project = j.createFreeStyleProject("on-spot");
        project.addProperty(new ParametersDefinitionProperty(new StringParameterDefinition("BRANCH", "main")));
        project.setQuietPeriod(0);
        FreeStyleBuild build = j.buildAndAssertSuccess(project);
        j.jenkins.getQueue().clear();
        // a build with a parameter, as it was running when the agent was evicted
        build.replaceAction(new ParametersAction(List.<ParameterValue>of(new StringParameterValue("BRANCH", "fix"))));

        SpotEvictionListener listener = spy(new SpotEvictionListener());
        AzureVMAgent agent = mock(AzureVMAgent.class);
        doReturn(true).when(listener).isEvicted(agent);
        listener.handleOffline(mock(AzureVMComputer.class), agent, List.of(build));

        verify(agent).deprovision(any());
        j.waitUntilNoActivity();
        FreeStyleBuild again = project.getLastBuild();
        assertThat(again.getNumber(), is(2));
        assertThat(again.getCauses().get(0).getShortDescription(), containsString("evicted"));
        assertThat(again.getAction(ParametersAction.class).getParameter("BRANCH").getValue(), is("fix"));
    }

    @Test
    void agentWhoseVirtualMachineStillExistsIsKept(JenkinsRule j) throws Exception {
        SpotEvictionListener listener = spy(new SpotEvictionListener());
        AzureVMAgent agent = mock(AzureVMAgent.class);
        doReturn(false).when(listener).isEvicted(agent);

        listener.handleOffline(mock(AzureVMComputer.class), agent, List.of());

        verify(agent, never()).deprovision(any());
    }
}
