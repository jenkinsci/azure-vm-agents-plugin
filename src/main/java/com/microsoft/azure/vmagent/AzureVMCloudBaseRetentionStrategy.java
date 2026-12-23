package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.schedule.AgentSchedule;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import com.microsoft.azure.vmagent.util.TemplateUtil;
import hudson.model.Computer;
import hudson.model.Executor;
import hudson.model.ExecutorListener;
import hudson.model.Queue;
import hudson.slaves.OfflineCause;
import hudson.slaves.RetentionStrategy;
import jenkins.model.Jenkins;
import org.kohsuke.stapler.DataBoundSetter;

import java.io.Serializable;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

public abstract class AzureVMCloudBaseRetentionStrategy extends RetentionStrategy<AzureVMComputer>
        implements Serializable, ExecutorListener {

    private static final Logger LOGGER = Logger.getLogger(AzureVMCloudBaseRetentionStrategy.class.getName());

    private static final transient long LAPSE_START_JENKINS = TimeUnit.MINUTES.toMillis(3);

    private List<AgentSchedule> schedules;

    private int maxUses;

    /**
     * @return how many builds an agent runs before it is deleted, 0 for no limit
     */
    public int getMaxUses() {
        return maxUses;
    }

    @DataBoundSetter
    public void setMaxUses(int maxUses) {
        this.maxUses = Math.max(maxUses, 0);
    }

    /**
     * Counts the builds of an agent, and stops it accepting builds once it has had the maximum number, so that it
     * is deleted when idle.
     */
    @Override
    public void taskAccepted(Executor executor, Queue.Task task) {
        if (maxUses <= 0 || !(executor.getOwner() instanceof AzureVMComputer computer)) {
            return;
        }
        AzureVMAgent agent = computer.getNode();
        if (agent != null && agent.countUse() >= maxUses) {
            LOGGER.log(Level.INFO, "Agent {0} has run {1} builds, deleting it when idle",
                    new Object[]{computer.getName(), maxUses});
            computer.setAcceptingTasks(false);
            agent.retire(Messages._Max_Uses_Reached(maxUses));
        }
    }

    /**
     * @return the windows during which a minimum number of agents is kept, never {@code null}.
     */
    public List<AgentSchedule> getSchedules() {
        return schedules == null ? List.of() : schedules;
    }

    @DataBoundSetter
    public void setSchedules(List<AgentSchedule> schedules) {
        this.schedules = schedules == null || schedules.isEmpty() ? null : new ArrayList<>(schedules);
    }

    /**
     * @return the number of agents to keep now, from the windows that are open, or 0.
     */
    public int getScheduledMinimumAgents() {
        return AgentSchedule.minimumAgents(schedules, ZonedDateTime.now());
    }

    /**
     * @param cloudName the cloud of the agents, as the template of an agent has no cloud after a restart
     * @param template  a template
     * @param filter    which agents to count
     * @return how many agents of the template in the cloud exist and match the filter.
     */
    static int countAgents(String cloudName, AzureVMAgentTemplate template, Predicate<AzureVMComputer> filter) {
        return countAgents(cloudName, template, filter, Jenkins.get().getComputers());
    }

    static int countAgents(String cloudName, AzureVMAgentTemplate template, Predicate<AzureVMComputer> filter,
                           Computer... computers) {
        int count = 0;
        for (Computer computer : computers) {
            if (computer instanceof AzureVMComputer azureComputer) {
                AzureVMAgent agent = azureComputer.getNode();
                if (agent != null && Objects.equals(cloudName, agent.getCloudName())
                        && TemplateUtil.checkSame(agent.getTemplate(), template)
                        && filter.test(azureComputer)) {
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * @param computer an agent
     * @return whether the agent can run builds, or will once it is connected or started again: not stopped when
     *     idle, retiring or taken offline by a user. An agent being started counts, although it does not accept
     *     builds until it is connected.
     */
    static boolean isUsable(AzureVMComputer computer) {
        AzureVMAgent agent = computer.getNode();
        if (agent == null || computer.getOfflineCause() instanceof OfflineCause.UserCause) {
            return false;
        }
        return AzureVMCloud.isStarting(agent)
                || computer.isAcceptingTasks() && !(computer.isOffline() && agent.isEligibleForReuse());
    }

    /**
     * Agents keep the retention strategy they were created with, so this reads the schedules configured now.
     *
     * @param agent an agent
     * @return the schedules of the template of the agent in its cloud, whatever its retention strategy, or none if
     *     the template was removed or changed
     */
    static List<AgentSchedule> currentSchedules(AzureVMAgent agent) {
        AzureVMCloud cloud = agent.getCloud();
        if (cloud != null) {
            for (AzureVMAgentTemplate template : cloud.getVmTemplates()) {
                if (TemplateUtil.checkSame(template, agent.getTemplate())) {
                    return template.getRetentionStrategy() instanceof AzureVMCloudBaseRetentionStrategy strategy
                            ? strategy.getSchedules() : List.of();
                }
            }
        }
        return List.of();
    }

    /**
     * @param agent an agent
     * @return the number of agents of its template to keep now
     */
    static int currentMinimumAgents(AzureVMAgent agent) {
        return AgentSchedule.minimumAgents(currentSchedules(agent), ZonedDateTime.now());
    }

    /**
     * @return whether an agent that stops when idle needs stopping after Jenkins started: not if it is being
     *     started or deleted, is to be deleted, or was saved as already stopped and reusable
     */
    static boolean needsShutdownAfterRestart(AzureVMAgent agent) {
        // scale set instances can't be stopped, only deleted
        return agent.getTemplate().isShutdownOnIdle() && agent.getScaleSetInstance() == null
                && !agent.isCleanUpBlocked() && !agent.isEligibleForReuse()
                && !agent.isRetired() && agent.getCleanUpAction() != CleanUpAction.DELETE;
    }

    /**
     * Takes an idle retired agent offline, for the clean up to delete: it takes no more builds, and one that
     * connected again after a restart retired it would otherwise stay online, also when idle agents are kept.
     *
     * @return whether it was taken offline
     */
    static boolean takeOfflineIfRetired(AzureVMComputer computer) {
        AzureVMAgent agent = computer.getNode();
        if (agent == null || !agent.isRetired() || !computer.isIdle() || !computer.isOnline()) {
            return false;
        }
        LOGGER.log(Level.INFO, "Agent {0} is retired, taking it offline to be deleted", computer.getName());
        computer.setTemporaryOfflineCause(new OfflineCause.IdleOfflineCause());
        return true;
    }

    public void resetShutdownVMStatus(final AzureVMAgent agent) {
        Computer computer = Jenkins.get().toComputer();
        if (computer != null
                && System.currentTimeMillis() - computer.getConnectTime() < LAPSE_START_JENKINS) {
            Computer.threadPoolForRemoting.submit(new Runnable() {
                @Override
                public void run() {
                    if (needsShutdownAfterRestart(agent)) {
                        agent.setEligibleForReuse(false);
                        try {
                            agent.shutdownAndBlockCleanUp(agent.getCleanUpReason());
                        } catch (AzureCloudException e) {
                            // left for the clean up, which shuts it down
                            LOGGER.log(Level.WARNING, "Could not shut down " + agent.getNodeName()
                                    + " after a restart", e);
                        }
                    }
                }
            });
        }
    }
}
