package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.util.CleanUpAction;
import hudson.Extension;
import hudson.model.AbstractBuild;
import hudson.model.AbstractProject;
import hudson.model.Action;
import hudson.model.Cause;
import hudson.model.CauseAction;
import hudson.model.Computer;
import hudson.model.Executor;
import hudson.model.ParametersAction;
import hudson.model.Queue;
import hudson.slaves.ComputerListener;
import hudson.slaves.OfflineCause;
import jenkins.model.Jenkins;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Removes agents on spot virtual machines that Azure evicted, which are deleted with them, as soon as they go
 * offline, so that builds are not left waiting for them to come back. Freestyle builds that were running on them are
 * scheduled again; Pipeline builds can retry with {@code retry(conditions: [agent()], count: 2)}, which applies when
 * the agent is removed.
 */
@Extension
public class SpotEvictionListener extends ComputerListener {

    private static final Logger LOGGER = Logger.getLogger(SpotEvictionListener.class.getName());

    @Override
    public void onOffline(Computer c, OfflineCause cause) {
        if (!(c instanceof AzureVMComputer computer)) {
            return;
        }
        AzureVMAgent agent = computer.getNode();
        // an agent taken offline by a user or by the plugin is not evicted
        if (agent == null || !agent.getTemplate().isSpotInstance() || agent.isCleanUpBlocked()
                || cause instanceof OfflineCause.UserCause || cause instanceof OfflineCause.SimpleOfflineCause) {
            return;
        }
        // before the builds end, as they fail without the agent
        List<AbstractBuild<?, ?>> builds = runningBuilds(computer);
        Computer.threadPoolForRemoting.submit(() -> handleOffline(computer, agent, builds));
    }

    void handleOffline(AzureVMComputer computer, AzureVMAgent agent, List<AbstractBuild<?, ?>> builds) {
        try {
            if (!isEvicted(agent)) {
                return;
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Could not check whether spot VM " + agent.getNodeName() + " was evicted", e);
            return;
        }
        LOGGER.log(Level.INFO, "Spot VM {0} was evicted, removing the agent and scheduling {1} build(s) again",
                new Object[]{agent.getNodeName(), builds.size()});
        builds.forEach(SpotEvictionListener::scheduleAgain);
        try {
            agent.blockCleanUpAction();
            agent.deprovision(Messages._Spot_Evicted());
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Could not remove evicted agent " + agent.getNodeName(), e);
            agent.setCleanUpAction(CleanUpAction.DELETE, Messages._Spot_Evicted());
        }
    }

    /**
     * With the eviction policy the plugin uses, Azure deletes an evicted VM.
     */
    boolean isEvicted(AzureVMAgent agent) throws Exception {
        return !AzureVMManagementServiceDelegate.virtualMachineExists(agent);
    }

    static List<AbstractBuild<?, ?>> runningBuilds(Computer computer) {
        List<AbstractBuild<?, ?>> builds = new ArrayList<>();
        for (Executor executor : computer.getAllExecutors()) {
            if (executor.getCurrentExecutable() instanceof AbstractBuild<?, ?> build) {
                builds.add(build);
            }
        }
        return builds;
    }

    /**
     * Schedules a build again, with its causes and parameters.
     *
     * @param build a build that was running on an evicted agent
     */
    static void scheduleAgain(AbstractBuild<?, ?> build) {
        AbstractProject<?, ?> project = build.getProject();
        List<Action> actions = new ArrayList<>();
        actions.add(new CauseAction(new SpotEvictionCause(build)));
        ParametersAction parameters = build.getAction(ParametersAction.class);
        if (parameters != null) {
            actions.add(parameters);
        }
        Queue.Item item = Jenkins.get().getQueue().schedule2(project, 0, actions).getItem();
        if (item == null) {
            LOGGER.log(Level.WARNING, "Could not schedule {0} again", build);
        }
    }

    /**
     * Why a build was scheduled again.
     */
    public static class SpotEvictionCause extends Cause {

        private final String build;

        public SpotEvictionCause(AbstractBuild<?, ?> build) {
            this.build = build.getFullDisplayName();
        }

        @Override
        public String getShortDescription() {
            return Messages.Spot_Evicted_Build_Scheduled_Again(build);
        }
    }
}
