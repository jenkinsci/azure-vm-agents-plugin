package com.microsoft.azure.vmagent.scaleset;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.XmlFile;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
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

    /**
     * @param file where the instances are kept, null to only keep them in memory
     */
    public ScaleSetInstanceRegistry(@CheckForNull File file) {
        this.file = file == null ? null : new XmlFile(Jenkins.XSTREAM2, file);
        if (this.file != null && this.file.exists()) {
            try {
                this.file.unmarshal(this);
            } catch (IOException e) {
                LOGGER.log(Level.WARNING, "Could not read the scale set instances the plugin added", e);
            }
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
        long now = System.currentTimeMillis();
        for (ScaleSetInstance scaleSetInstance : added) {
            entries.removeIf(entry -> entry.instance.equals(scaleSetInstance));
            entries.add(new Entry(cloudName, templateName, scaleSetInstance, now));
        }
        save();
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
        if (file == null) {
            return;
        }
        try {
            file.write(this);
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Could not save the scale set instances the plugin added", e);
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
