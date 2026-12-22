package com.microsoft.azure.vmagent.initscript;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.ExtensionPoint;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import java.io.IOException;
import java.io.Serializable;

/**
 * Where the initialization script of a template's agents comes from, such as the template itself or a URL. Other
 * plugins can add sources.
 */
public abstract class InitScriptSource extends AbstractDescribableImpl<InitScriptSource>
        implements ExtensionPoint, Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * @return the script, fetched for each deployment by a source that fetches it, so that new agents get its
     *     current version
     * @throws IOException if it can't be fetched
     */
    public abstract String getScript() throws IOException;

    /**
     * @return the script, if it is kept in the template; null if it is fetched
     */
    @CheckForNull
    public String getInlineScript() {
        return null;
    }

    /**
     * The descriptor of a source of initialization scripts.
     */
    public abstract static class InitScriptSourceDescriptor extends Descriptor<InitScriptSource> {
    }
}
