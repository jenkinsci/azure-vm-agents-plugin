package com.microsoft.azure.vmagent.scaleset;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.XmlFile;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;

/**
 * The scale set instances the plugin added, so that it only ever deletes those, and can count them.
 *
 * <p>Uniform scale set instances can't be tagged one by one, so the plugin keeps track of them here, in a file in
 * the Jenkins home that survives restarts. An instance is registered as soon as the scale out that added it is seen,
 * before its agent exists, and unregistered once it is deleted.
 */
@Restricted(NoExternalUse.class)
public final class ScaleSetInstanceRegistry {

    private static final Logger LOGGER = Logger.getLogger(ScaleSetInstanceRegistry.class.getName());

    private static final String FILE_NAME = "azure-vm-agents-scale-set-instances.xml";

    private static ScaleSetInstanceRegistry instance;

    @CheckForNull
    private final transient XmlFile file;

    private final List<Entry> entries = new ArrayList<>();

    /** Scale outs that have started and whose instances are not registered yet. */
    private List<PendingScaleOut> pendingScaleOuts = new ArrayList<>();

    /**
     * @param file where the instances are kept, null to only keep them in memory
     */
    public ScaleSetInstanceRegistry(@CheckForNull File file) {
        this.file = file == null ? null : new XmlFile(Jenkins.XSTREAM2, file);
        if (this.file != null && this.file.exists()) {
            try {
                this.file.unmarshal(this);
            } catch (IOException e) {
                setAside(file, e);
            }
        }
    }

    /**
     * Moves a file that could not be read out of the way, so that it is not overwritten when the registry is next
     * saved, and starts with no instances: those it records are no longer counted or cleaned up, so the file is kept
     * for an administrator to recover them from.
     */
    private void setAside(File unreadable, IOException e) {
        entries.clear();
        pendingScaleOuts = new ArrayList<>();
        File aside = new File(unreadable.getPath() + ".unreadable-" + System.currentTimeMillis());
        try {
            Files.move(unreadable.toPath(), aside.toPath(), StandardCopyOption.REPLACE_EXISTING);
            LOGGER.log(Level.SEVERE, "Could not read the scale set instances the plugin added, which are no longer "
                    + "counted or deleted: the file was moved to " + aside + " to recover them from", e);
        } catch (IOException moveFailure) {
            e.addSuppressed(moveFailure);
            throw new UncheckedIOException("Could not read the scale set instances the plugin added from " + unreadable
                    + ", or move the file out of the way", e);
        }
    }

    /**
     * @return the instances the plugin added, kept in the Jenkins home
     */
    public static synchronized ScaleSetInstanceRegistry get() {
        if (instance == null) {
            instance = new ScaleSetInstanceRegistry(new File(Jenkins.get().getRootDir(), FILE_NAME));
        }
        return instance;
    }

    /**
     * Records instances the plugin added to a scale set for a template.
     */
    public synchronized void register(String cloudName, String templateName, Collection<ScaleSetInstance> added) {
        register(cloudName, templateName, added, null);
    }

    /**
     * Records the instances a scale out added, and that it finished.
     */
    public synchronized void register(String cloudName, String templateName, Collection<ScaleSetInstance> added,
                                      @CheckForNull PendingScaleOut scaleOut) {
        long now = System.currentTimeMillis();
        for (ScaleSetInstance scaleSetInstance : added) {
            entries.removeIf(entry -> entry.instance.equals(scaleSetInstance));
            entries.add(new Entry(cloudName, templateName, scaleSetInstance, now));
        }
        if (scaleOut != null) {
            pendingScaleOuts().remove(scaleOut);
        }
        save();
    }

    /**
     * Records the instances a running scale out added, as its own, so that if Jenkins stops before it finishes its
     * instances are kept as those it finds afterwards are.
     */
    public synchronized void register(PendingScaleOut scaleOut, Collection<ScaleSetInstance> added) {
        long now = System.currentTimeMillis();
        for (ScaleSetInstance scaleSetInstance : added) {
            entries.removeIf(entry -> entry.instance.equals(scaleSetInstance));
            Entry entry = new Entry(scaleOut.cloudName, scaleOut.templateName, scaleSetInstance, now);
            entry.scaleOutStarted = scaleOut.started;
            entries.add(entry);
        }
        save();
    }

    /**
     * Records that a scale out is starting, before the capacity of the scale set changes, so that the instances it
     * adds can be found and deleted even if Jenkins stops before they are known.
     *
     * @param scaleSetId the unique ID of the scale set
     * @param before     the VM IDs of its instances before the scale out
     * @param keep       whether the instances it adds are kept if it fails, for the template's "keep failed
     *                   deployments" setting; recorded now, as it may be found to have failed after a restart
     */
    public synchronized PendingScaleOut startScaleOut(String cloudName, String templateName, String resourceGroup,
                                                      String scaleSetName, @CheckForNull String scaleSetId,
                                                      Set<String> before, boolean keep) {
        PendingScaleOut scaleOut = new PendingScaleOut(cloudName, templateName, resourceGroup, scaleSetName,
                scaleSetId, before, System.currentTimeMillis());
        scaleOut.keep = keep;
        pendingScaleOuts().add(scaleOut);
        try {
            write();
        } catch (IOException e) {
            // without the record, the instances it adds could not be found again after a restart
            pendingScaleOuts().remove(scaleOut);
            throw new UncheckedIOException("Could not record the scale out of scale set " + scaleSetName, e);
        }
        return scaleOut;
    }

    /**
     * Forgets a scale out that finished, once its instances are registered.
     */
    public synchronized void finish(PendingScaleOut scaleOut) {
        if (pendingScaleOuts().remove(scaleOut)) {
            save();
        }
    }

    /**
     * Gives up on a scale out that failed, or whose instances could not be found, leaving it for the clean up, which
     * finds the instances it added once Azure has finished with the scale set: a scale out that timed out can still
     * add some.
     */
    public synchronized void abandon(PendingScaleOut scaleOut) {
        scaleOut.running = false;
        if (pendingScaleOuts().contains(scaleOut)) {
            save();
        }
    }

    /**
     * @return the scale outs that are not running: abandoned, or left when Jenkins stopped
     */
    public synchronized List<PendingScaleOut> getAbandonedScaleOuts() {
        return pendingScaleOuts().stream().filter(scaleOut -> !scaleOut.running).toList();
    }

    /**
     * @return the scale outs recorded, running or not
     */
    public synchronized List<PendingScaleOut> getPendingScaleOuts() {
        return List.copyOf(pendingScaleOuts());
    }

    /**
     * Records the instances an abandoned scale out added that are not recorded already, as added when it started,
     * so that the clean up deletes those without an agent; and forgets the scale out.
     */
    public synchronized void resolve(PendingScaleOut scaleOut, Collection<ScaleSetInstance> added) {
        for (ScaleSetInstance scaleSetInstance : added) {
            Entry registered = entries.stream().filter(entry -> entry.instance.equals(scaleSetInstance))
                    .findFirst().orElse(null);
            if (registered == null) {
                LOGGER.log(Level.INFO, "Found scale set instance {0}, added while Jenkins was not watching",
                        scaleSetInstance);
                Entry entry = new Entry(scaleOut.cloudName, scaleOut.templateName, scaleSetInstance,
                        scaleOut.started);
                entry.kept = scaleOut.keep;
                entries.add(entry);
            } else if (scaleOut.keep && registered.scaleOutStarted == scaleOut.started) {
                // registered by this scale out before Jenkins stopped, but not yet kept as an instance of a failed
                // one; not one a later scale out added
                registered.kept = true;
            }
        }
        pendingScaleOuts().remove(scaleOut);
        save();
    }

    private List<PendingScaleOut> pendingScaleOuts() {
        // null when read from a file written before scale outs were recorded
        if (pendingScaleOuts == null) {
            pendingScaleOuts = new ArrayList<>();
        }
        return pendingScaleOuts;
    }

    /**
     * Forgets an instance, once it is deleted.
     */
    public synchronized void unregister(ScaleSetInstance scaleSetInstance) {
        if (entries.removeIf(entry -> entry.instance.equals(scaleSetInstance))) {
            save();
        }
    }

    /**
     * Keeps an instance that failed to become an agent, for the template's "keep failed deployments" setting: the
     * clean up leaves it alone, and it still counts towards the limits until it is deleted.
     */
    public synchronized void keep(ScaleSetInstance scaleSetInstance) {
        for (Entry entry : entries) {
            if (entry.instance.equals(scaleSetInstance)) {
                entry.kept = true;
            }
        }
        save();
    }

    /**
     * Records that the instance has no agent: since it was added if it never had one, otherwise from now, unless it
     * already had none.
     *
     * @return since when it has had no agent, in milliseconds since the epoch
     */
    public synchronized long noAgent(ScaleSetInstance scaleSetInstance, long now) {
        for (Entry entry : entries) {
            if (entry.instance.equals(scaleSetInstance)) {
                if (!entry.hadAgent) {
                    return entry.created;
                }
                if (entry.orphanedSince == 0) {
                    entry.orphanedSince = now;
                    save();
                }
                return entry.orphanedSince;
            }
        }
        return now;
    }

    /**
     * Records that the instance has an agent.
     */
    public synchronized void hasAgent(ScaleSetInstance scaleSetInstance) {
        for (Entry entry : entries) {
            if (entry.instance.equals(scaleSetInstance) && (!entry.hadAgent || entry.orphanedSince != 0)) {
                entry.hadAgent = true;
                entry.orphanedSince = 0;
                save();
            }
        }
    }

    public synchronized List<Entry> getEntries() {
        return new ArrayList<>(entries);
    }

    /**
     * @return the number of instances the plugin added for each template of the cloud
     */
    public synchronized Map<String, Integer> countsByTemplate(String cloudName) {
        Map<String, Integer> counts = new TreeMap<>();
        for (Entry entry : entries) {
            if (entry.cloudName.equals(cloudName)) {
                counts.merge(entry.templateName, 1, Integer::sum);
            }
        }
        return counts;
    }

    private void save() {
        try {
            write();
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Could not save the scale set instances the plugin added", e);
        }
    }

    private void write() throws IOException {
        if (file != null) {
            file.write(this);
        }
    }

    /**
     * A scale out that started; running until it finishes or is abandoned, and not running when read back after
     * Jenkins restarted.
     */
    public static final class PendingScaleOut {
        private final String cloudName;
        private final String templateName;
        private final String resourceGroup;
        private final String scaleSetName;
        @CheckForNull
        private final String scaleSetId;
        private final Set<String> before;
        private final long started;
        /** Whether the instances it added are kept, as those of a failed scale out of a template that keeps them. */
        private boolean keep;
        private transient boolean running;

        PendingScaleOut(String cloudName, String templateName, String resourceGroup, String scaleSetName,
                        @CheckForNull String scaleSetId, Set<String> before, long started) {
            this.cloudName = cloudName;
            this.templateName = templateName;
            this.resourceGroup = resourceGroup;
            this.scaleSetName = scaleSetName;
            this.scaleSetId = scaleSetId;
            this.before = new TreeSet<>(before);
            this.started = started;
            this.running = true;
        }

        public String getCloudName() {
            return cloudName;
        }

        public String getResourceGroup() {
            return resourceGroup;
        }

        public String getScaleSetName() {
            return scaleSetName;
        }

        @CheckForNull
        public String getScaleSetId() {
            return scaleSetId;
        }

        /**
         * @return when it started, in milliseconds since the epoch
         */
        public long getStarted() {
            return started;
        }

        public Set<String> getBefore() {
            return Collections.unmodifiableSet(before);
        }
    }

    /**
     * An instance the plugin added.
     */
    public static final class Entry {
        private final String cloudName;
        private final String templateName;
        private final ScaleSetInstance instance;
        private final long created;
        private boolean kept;
        /** When the scale out that registered it while running started; 0 for one registered otherwise. */
        private long scaleOutStarted;
        /** Whether it was seen with an agent. */
        private boolean hadAgent;
        /** Since when it has had no agent after having one, in milliseconds since the epoch; 0 while it has one. */
        private long orphanedSince;

        Entry(String cloudName, String templateName, ScaleSetInstance instance, long created) {
            this.cloudName = cloudName;
            this.templateName = templateName;
            this.instance = instance;
            this.created = created;
        }

        public String getCloudName() {
            return cloudName;
        }

        public String getTemplateName() {
            return templateName;
        }

        public ScaleSetInstance getInstance() {
            return instance;
        }

        /** @return when the plugin saw the instance was added, in milliseconds since the epoch */
        public long getCreated() {
            return created;
        }

        public boolean isKept() {
            return kept;
        }
    }
}
