#!/usr/bin/env python3
"""
Migrates Configuration as Code (JCasC) YAML for the Azure VM Agents plugin to the current format:

* operating system specific settings move under `operatingSystem`,
* the image settings (imageTopLevelType, builtInImage, imageReference, install*) become `image`,
* the storage account settings become `storageAccount`, the resource group settings `resourceGroup`,
* the retention strategies use their short names (idle, pool, once),
* `ephemeralOSDisk`, `osDiskSize` and `osDiskStorageAccountType` become `osDisk: managed` or `osDisk: ephemeral`,
* the `storageAccountType`, `diskCache`, `iops` and `throughputMBps` of a data disk become its `diskType`,
* the script of `initScript` becomes `initScript: inline: script`,
* `trustedLaunch` and `confidentialVM` become `securityType: trustedLaunch` or `securityType: confidentialVM`,
* `enableUAMI` and `uamiID` become `userAssignedIdentity: id`,
* settings whose default changed are written with the value that was used before.

Running it on migrated YAML changes nothing.

Usage:
    python3 migrate-jcasc.py jenkins.yaml > jenkins.migrated.yaml
    python3 migrate-jcasc.py --in-place jenkins.yaml

Needs ruamel.yaml (keeps comments and ordering) or PyYAML: pip install ruamel.yaml
See agent-template-migration.md for what changes.
"""
import argparse
import copy
import io
import sys

WINDOWS_SETTINGS = [
    "disableWindowsUpdates",
    "autoLogon",
    "domainName",
    "domainOUPath",
    "domainJoinCredentialsId",
    "agentServiceCredentialsId",
]
# old name: name under operatingSystem.windows.domainJoin
DOMAIN_JOIN_SETTINGS = {
    "domainName": "domainName",
    "domainJoinCredentialsId": "credentialsId",
    "domainOUPath": "ouPath",
}
LINUX_SETTINGS = ["executeInitScriptAsRoot"]
COMMON_SETTINGS = ["licenseType"]
LEGACY_SETTINGS = ["osType"] + WINDOWS_SETTINGS + LINUX_SETTINGS + COMMON_SETTINGS

# Settings that built-in images used to ignore, with the value that was used instead.
# None means the setting was not used at all.
BUILT_IN_IMAGE_IGNORED = {
    "noOfParallelJobs": 1,
    "jvmOptions": None,
    "doNotUseMachineIfInitFails": True,
}


def load_yaml():
    try:
        from ruamel.yaml import YAML

        yaml = YAML()
        yaml.preserve_quotes = True
        yaml.width = 4096
        yaml.indent(mapping=2, sequence=4, offset=2)

        def load(text):
            return yaml.load(text)

        def dump(data):
            out = io.StringIO()
            yaml.dump(data, out)
            return out.getvalue()

        def new_map():
            from ruamel.yaml.comments import CommentedMap

            return CommentedMap()

        return load, dump, new_map
    except ImportError:
        pass
    try:
        import yaml
    except ImportError:
        sys.exit("Install ruamel.yaml (recommended) or PyYAML: pip install ruamel.yaml")
    print("warning: ruamel.yaml not found, using PyYAML: comments are not kept", file=sys.stderr)

    def load(text):
        return yaml.safe_load(text)

    def dump(data):
        return yaml.safe_dump(data, sort_keys=False, default_flow_style=False, width=4096)

    return load, dump, dict


def is_windows_built_in_image(name):
    return str(name or "").startswith("Windows")


def migrate_template(template, new_map, keep_built_in_behaviour, log):
    name = template.get("templateName", "<unnamed>")
    if "image" in template:
        # already in the current format, where operatingSystem can be left out
        return False
    if "operatingSystem" in template:
        if any(key in template for key in LEGACY_SETTINGS):
            log(f"{name}: has both operatingSystem and old settings, left unchanged")
        return False

    selectors = [template.get(key) for key in ("imageTopLevelType", "builtInImage", "osType")]
    if any("${" in str(value) for value in selectors if value is not None):
        # the operating system depends on a variable that is only known when JCasC loads the file
        log(f"{name}: imageTopLevelType, builtInImage or osType uses a variable, left unchanged: "
            f"migrate it by hand, see agent-template-migration.md")
        return False

    built_in = str(template.get("imageTopLevelType", "basic")).lower() != "advanced"
    if built_in:
        windows = is_windows_built_in_image(template.get("builtInImage"))
    else:
        windows = str(template.get("osType", "Linux")) == "Windows"

    os_settings = new_map()
    if windows:
        for key in WINDOWS_SETTINGS + COMMON_SETTINGS:
            if key in DOMAIN_JOIN_SETTINGS:
                continue
            if key in template:
                os_settings[key] = template[key]
        if template.get("domainName"):
            # domain join settings are grouped, and only used when a domain is set
            domain_join = new_map()
            for key, new_key in DOMAIN_JOIN_SETTINGS.items():
                if template.get(key):
                    domain_join[new_key] = template[key]
            os_settings["domainJoin"] = domain_join
        elif any(template.get(key) for key in DOMAIN_JOIN_SETTINGS):
            log(f"{name}: dropped domain join settings without a domainName, they were not used")
        # Pre-installing SSH used to be a setting of the SSH launcher, defaulting to false.
        # It is now a Windows setting that defaults to true.
        launcher = template.get("launcher")
        pre_install_ssh = False
        if isinstance(launcher, dict) and isinstance(launcher.get("ssh"), dict):
            # copied as is, it may be a variable that JCasC resolves
            pre_install_ssh = launcher["ssh"].get("preInstallSsh", False)
        os_settings["preInstallSsh"] = pre_install_ssh
    else:
        if built_in and keep_built_in_behaviour:
            # built-in images always ran the initialization script as root
            if template.get("executeInitScriptAsRoot", True) is not True:
                log(f"{name}: executeInitScriptAsRoot was ignored for built-in images, set to what was used "
                    f"(true); use --apply-built-in-image-settings to keep {template['executeInitScriptAsRoot']!r}")
            os_settings["executeInitScriptAsRoot"] = True
        elif "executeInitScriptAsRoot" in template:
            os_settings["executeInitScriptAsRoot"] = template["executeInitScriptAsRoot"]
        elif not built_in:
            # it defaulted to false, it now defaults to true
            os_settings["executeInitScriptAsRoot"] = False
        if "licenseType" in template:
            os_settings["licenseType"] = template["licenseType"]

    dropped = [key for key in (LINUX_SETTINGS if windows else WINDOWS_SETTINGS) if key in template]
    if dropped:
        log(f"{name}: dropped {', '.join(dropped)}, which do not apply to "
            f"{'Windows' if windows else 'Linux'}")

    launcher = template.get("launcher")
    if isinstance(launcher, dict) and isinstance(launcher.get("ssh"), dict) and "preInstallSsh" in launcher["ssh"]:
        # copies, as YAML anchors can share the launcher between templates that are not migrated yet
        ssh = copy.copy(launcher["ssh"])
        ssh.pop("preInstallSsh")
        if ssh:
            launcher = copy.copy(launcher)
            launcher["ssh"] = ssh
            template["launcher"] = launcher
        else:
            template["launcher"] = "ssh"

    os_map = new_map()
    os_map["windows" if windows else "linux"] = os_settings
    keys = list(template.keys())
    position = min((keys.index(key) for key in LEGACY_SETTINGS if key in template), default=len(keys))
    position -= sum(1 for key in keys[:position] if key in LEGACY_SETTINGS)
    for key in LEGACY_SETTINGS:
        template.pop(key, None)
    if hasattr(template, "insert"):
        # ruamel.yaml: put it where the old settings were
        template.insert(position, "operatingSystem", os_map)
    else:
        template["operatingSystem"] = os_map

    if built_in:
        for key, used_value in BUILT_IN_IMAGE_IGNORED.items():
            if key not in template:
                if keep_built_in_behaviour and used_value is not None:
                    # the default no longer matches what was used
                    template[key] = used_value
                continue
            if template[key] == used_value or (used_value is None and not template[key]):
                continue
            if keep_built_in_behaviour:
                configured = template[key]
                if used_value is None:
                    template.pop(key)
                else:
                    template[key] = used_value
                log(f"{name}: {key} was ignored for built-in images, set to what was used "
                    f"({'unset' if used_value is None else used_value}); "
                    f"use --apply-built-in-image-settings to keep {configured!r}")
            else:
                log(f"{name}: {key} now applies to the built-in image")
    return True


# settings that decide what other settings mean
SELECTORS = ["imageTopLevelType", "builtInImage", "osType", "storageAccountNameReferenceType"]
IMAGE_SETTINGS = ["imageTopLevelType", "builtInImage", "installGit", "installMaven", "installDocker",
                  "installQemu", "imageReference"]
STORAGE_SETTINGS = ["storageAccountNameReferenceType", "newStorageAccountName", "existingStorageAccountName",
                    "useEntraIdForStorageAccount"]
RESOURCE_GROUP_SETTINGS = ["resourceGroupReferenceType", "newResourceGroupName", "existingResourceGroupName"]
RETENTION_SYMBOLS = {
    "azureVMCloudRetentionStrategy": "idle",
    "azureVMCloudRetension": "idle",
    "azureVMCloudRetensionStrategy": "idle",
    "azureVMCloudPool": "pool",
    "azureVMCloudPoolRetentionStrategy": "pool",
    "azureVMCloudOnce": "once",
    "azureVMCloudOnceRetentionStrategy": "once",
}


OS_DISK_SETTINGS = ["ephemeralOSDisk", "osDiskSize", "osDiskStorageAccountType"]
SECURITY_SETTINGS = ["trustedLaunch", "confidentialVM"]
IDENTITY_SETTINGS = ["enableUAMI", "uamiID"]
# the spellings of a boolean JCasC reads (YAML 1.1), and blank, which leaves the setting out
YAML_BOOLEANS = {
    "true": True, "yes": True, "y": True, "on": True,
    "false": False, "no": False, "n": False, "off": False, "": False,
}


def uses_variable(mapping, keys):
    """Whether one of the settings is a variable, only known when JCasC loads the file."""
    return any("${" in str(mapping.get(key)) for key in keys if mapping.get(key) is not None)


def is_ambiguous_template(template):
    """Whether a variable decides the image or storage account, which is only known when JCasC loads the file."""
    if uses_variable(template, SELECTORS):
        return True
    # the first image setting that is set decides the kind of custom image
    if uses_variable(template.get("imageReference") or {}, ["uri", "id", "galleryName"]):
        return True
    # without the type, whichever storage account name is set decides
    return template.get("storageAccountNameReferenceType") in (None, "") and uses_variable(
        template, ["newStorageAccountName", "existingStorageAccountName"])


def is_blank(value):
    """Like StringUtils.isBlank in the plugin."""
    return value is None or str(value).strip() == ""


def is_existing(mapping, type_key, new_key, existing_key):
    """Whether new or existing is selected; without the type, the plugin uses whichever name is set."""
    reference_type = mapping.get(type_key)
    if is_blank(reference_type):
        return is_blank(mapping.get(new_key)) and not is_blank(mapping.get(existing_key))
    return str(reference_type).strip().lower() == "existing"


def replace_settings(mapping, old_keys, new_key, value):
    """Replaces the old settings with one new setting, where the first of them was."""
    keys = list(mapping.keys())
    position = min((keys.index(key) for key in old_keys if key in mapping), default=len(keys))
    position -= sum(1 for key in keys[:position] if key in old_keys)
    for key in old_keys:
        mapping.pop(key, None)
    if value is None:
        return
    if hasattr(mapping, "insert"):
        mapping.insert(position, new_key, value)
    else:
        mapping[new_key] = value


def copy_if_set(source, source_key, target, target_key=None):
    if source.get(source_key) not in (None, ""):
        target[target_key or source_key] = source[source_key]


def build_image(template, new_map, log):
    name = template.get("templateName", "<unnamed>")
    image = new_map()
    if str(template.get("imageTopLevelType", "basic")).lower() != "advanced":
        built_in = new_map()
        if template.get("builtInImage"):
            built_in["name"] = template["builtInImage"]
        else:
            log(f"{name}: no builtInImage, now uses the default built-in image, Ubuntu 26.04")
        for tool in ("installGit", "installMaven", "installDocker", "installQemu"):
            if template.get(tool) not in (None, False):
                built_in[tool] = template[tool]
        image["builtIn"] = built_in
        return image
    reference = template.get("imageReference") or {}
    if reference.get("uri"):
        image["vhd"] = {"uri": reference["uri"]}
    elif reference.get("id"):
        image["managed"] = {"id": reference["id"]}
    elif reference.get("galleryName"):
        gallery = new_map()
        copy_if_set(reference, "galleryResourceGroup", gallery, "resourceGroup")
        copy_if_set(reference, "galleryName", gallery)
        copy_if_set(reference, "galleryImageDefinition", gallery, "definition")
        copy_if_set(reference, "galleryImageVersion", gallery, "version")
        copy_if_set(reference, "gallerySubscriptionId", gallery, "subscriptionId")
        if reference.get("galleryImageSpecialized") not in (None, False):
            gallery["specialized"] = reference["galleryImageSpecialized"]
        image["gallery"] = gallery
    else:
        marketplace = new_map()
        for key in ("publisher", "offer", "sku", "version"):
            copy_if_set(reference, key, marketplace)
        image["marketplace"] = marketplace
    return image


# data disk SKU: its type, and whether that type is cached (others set their IOPS and throughput)
DATA_DISK_TYPES = {
    "standard_lrs": ("standardHDD", True),
    "standardssd_lrs": ("standardSSD", True),
    "premium_lrs": ("premiumSSD", True),
    "standardssd_zrs": ("standardSSD", True),
    "premium_zrs": ("premiumSSD", True),
    "premiumv2_lrs": ("premiumSSDv2", False),
    "ultrassd_lrs": ("ultraDisk", False),
}
DATA_DISK_SETTINGS = ["storageAccountType", "diskCache", "iops", "throughputMBps"]


def migrate_data_disk(disk, new_map, name, log):
    """Moves the SKU, caching and performance of a data disk into its diskType; true if anything changed."""
    if not any(key in disk for key in DATA_DISK_SETTINGS):
        return False
    if "diskType" in disk:
        log(f"{name}: a data disk has both diskType and old disk settings, the old ones are dropped")
        for key in DATA_DISK_SETTINGS:
            disk.pop(key, None)
        return True
    sku = disk.get("storageAccountType")
    sku = "Standard_LRS" if is_blank(sku) else str(sku)
    if sku.lower() not in DATA_DISK_TYPES:
        log(f"{name}: data disk type {sku} is unknown or uses a variable, left unchanged")
        return False
    symbol, cached = DATA_DISK_TYPES[sku.lower()]
    settings = new_map()
    if cached:
        copy_if_set(disk, "diskCache", settings)
        if sku.lower().endswith("_zrs"):
            settings["zoneRedundant"] = True
    else:
        copy_if_set(disk, "iops", settings)
        copy_if_set(disk, "throughputMBps", settings)
    disk_type = new_map()
    disk_type[symbol] = settings
    for key in DATA_DISK_SETTINGS:
        disk.pop(key, None)
    disk["diskType"] = disk_type
    return True


def migrate_os_disk(template, new_map, name, log):
    """Moves the OS disk settings into osDisk, managed or ephemeral; true if anything changed."""
    if not any(key in template for key in OS_DISK_SETTINGS):
        return False
    if "osDisk" in template:
        log(f"{name}: has both osDisk and old OS disk settings, the old ones are dropped")
        for key in OS_DISK_SETTINGS:
            template.pop(key, None)
        return True
    ephemeral = template.get("ephemeralOSDisk")
    if isinstance(ephemeral, dict):
        # from the release after 1139: the ephemeral OS disk's settings
        settings = new_map()
        settings.update(ephemeral)
        kind = "ephemeral"
    elif ephemeral is None or str(ephemeral).strip().lower() in YAML_BOOLEANS:
        settings = new_map()
        kind = "ephemeral" if ephemeral is not None and YAML_BOOLEANS[str(ephemeral).strip().lower()] else "managed"
    else:
        # a variable, or a value JCasC would refuse
        log(f"{name}: ephemeralOSDisk is {ephemeral!r}, left unchanged: use osDisk: ephemeral for an ephemeral "
            f"OS disk, or osDisk: managed")
        return False
    disk_type = template.get("osDiskStorageAccountType")
    if not is_blank(disk_type):
        if kind == "managed":
            settings["storageAccountType"] = disk_type
        else:
            log(f"{name}: osDiskStorageAccountType is dropped, an ephemeral OS disk has no disk type")
    size = template.get("osDiskSize")
    if not is_blank(size) and str(size).strip() != "0":
        settings["size"] = size
    os_disk = None
    # a managed disk with the default settings is the default
    if kind == "ephemeral" or settings:
        os_disk = new_map()
        os_disk[kind] = settings
    replace_settings(template, OS_DISK_SETTINGS, "osDisk", os_disk)
    return True


def is_true(value):
    """Whether JCasC reads the setting as true; None for a variable or a value it would refuse."""
    return YAML_BOOLEANS.get(str(value).strip().lower()) if value is not None else False


def migrate_security_type(template, new_map, name, log):
    """Replaces trustedLaunch and confidentialVM with securityType; true if anything changed."""
    if not any(key in template for key in SECURITY_SETTINGS):
        return False
    if "securityType" in template:
        log(f"{name}: has both securityType and trustedLaunch or confidentialVM, the old ones are dropped")
        replace_settings(template, SECURITY_SETTINGS, "securityType", None)
        return True
    trusted = is_true(template.get("trustedLaunch"))
    # JCasC skips a null or blank attribute, so only a mapping, empty or not, makes a confidential VM
    if template.get("confidentialVM") is not None:
        confidential = template.get("confidentialVM")
        if not isinstance(confidential, dict):
            log(f"{name}: confidentialVM is {confidential!r}, left unchanged: use securityType: confidentialVM")
            return False
        if trusted:
            log(f"{name}: trustedLaunch is dropped, a confidential VM has secure boot and a vTPM already")
        if confidential:
            settings = new_map()
            settings.update(confidential)
            security = new_map()
            security["confidentialVM"] = settings
        else:
            security = "confidentialVM"
    elif trusted is None:
        log(f"{name}: trustedLaunch is {template['trustedLaunch']!r}, left unchanged: use securityType: "
            f"trustedLaunch, or leave it out for a standard VM")
        return False
    else:
        # a standard VM is the default
        security = "trustedLaunch" if trusted else None
    replace_settings(template, SECURITY_SETTINGS, "securityType", security)
    return True


def migrate_identity(template, new_map, name, log):
    """Replaces enableUAMI and uamiID with userAssignedIdentity; true if anything changed."""
    if not any(key in template for key in IDENTITY_SETTINGS):
        return False
    if "userAssignedIdentity" in template:
        log(f"{name}: has both userAssignedIdentity and enableUAMI or uamiID, the old ones are dropped")
        replace_settings(template, IDENTITY_SETTINGS, "userAssignedIdentity", None)
        return True
    enabled = is_true(template.get("enableUAMI"))
    if enabled is None:
        log(f"{name}: enableUAMI is {template['enableUAMI']!r}, left unchanged: use userAssignedIdentity: id, "
            f"or leave it out for none")
        return False
    identity = None
    if enabled:
        identity = new_map()
        identity["id"] = template.get("uamiID") or ""
        if is_blank(template.get("uamiID")):
            log(f"{name}: enableUAMI is set without a uamiID: set userAssignedIdentity: id to its resource ID")
    elif not is_blank(template.get("uamiID")):
        log(f"{name}: uamiID is dropped, enableUAMI is not set")
    replace_settings(template, IDENTITY_SETTINGS, "userAssignedIdentity", identity)
    return True


def restructure_template(template, new_map, log):
    """Moves the image and storage account settings into their own types; true if anything changed."""
    name = template.get("templateName", "<unnamed>")
    changed = False
    if any(key in template for key in IMAGE_SETTINGS):
        if "image" in template:
            log(f"{name}: has both image and old image settings, the old ones are dropped")
            replace_settings(template, IMAGE_SETTINGS, "image", None)
        else:
            replace_settings(template, IMAGE_SETTINGS, "image", build_image(template, new_map, log))
        changed = True

    if any(key in template for key in STORAGE_SETTINGS) and "storageAccount" in template:
        log(f"{name}: has both storageAccount and old storage account settings, the old ones are dropped")
        replace_settings(template, STORAGE_SETTINGS, "storageAccount", None)
        changed = True
    elif any(key in template for key in STORAGE_SETTINGS):
        storage = None
        if is_existing(template, "storageAccountNameReferenceType", "newStorageAccountName",
                       "existingStorageAccountName"):
            existing = new_map()
            copy_if_set(template, "existingStorageAccountName", existing, "name")
            if template.get("useEntraIdForStorageAccount") not in (None, False):
                existing["useEntraId"] = template["useEntraIdForStorageAccount"]
            storage = new_map()
            storage["existing"] = existing
        else:
            created = new_map()
            if not is_blank(template.get("newStorageAccountName")):
                created["name"] = template["newStorageAccountName"]
            if template.get("useEntraIdForStorageAccount") not in (None, False):
                created["useEntraId"] = template["useEntraIdForStorageAccount"]
            if created:
                storage = new_map()
                storage["new"] = created
        # a new storage account with a generated name is the default
        replace_settings(template, STORAGE_SETTINGS, "storageAccount", storage)
        changed = True

    if migrate_os_disk(template, new_map, name, log):
        changed = True
    if migrate_security_type(template, new_map, name, log):
        changed = True
    if migrate_identity(template, new_map, name, log):
        changed = True

    # a script, not yet the source of one, which is a map
    if "initScript" in template and not isinstance(template["initScript"], dict):
        script = template["initScript"]
        if is_blank(script):
            del template["initScript"]
        else:
            inline = new_map()
            inline["script"] = script
            source = new_map()
            source["inline"] = inline
            # in its place, so that the order is kept
            template["initScript"] = source
        changed = True

    for disk in template.get("dataDisks") or []:
        if isinstance(disk, dict) and migrate_data_disk(disk, new_map, name, log):
            changed = True

    if "diskType" in template:
        if template.pop("diskType") != "managed":
            log(f"{name}: unmanaged disks are retired by Azure, the template now uses managed disks")
        changed = True

    retention = template.get("retentionStrategy")
    if isinstance(retention, dict):
        for old, new in RETENTION_SYMBOLS.items():
            if old in retention:
                renamed = new_map()
                renamed[new] = retention[old]
                template["retentionStrategy"] = renamed
                changed = True
                break
    elif isinstance(retention, str) and retention in RETENTION_SYMBOLS:
        template["retentionStrategy"] = RETENTION_SYMBOLS[retention]
        changed = True
    return changed


def keep_old_defaults(template, new_map, log):
    """Writes the settings whose default changed with the value that was used when they were left out."""
    name = template.get("templateName", "<unnamed>")
    if "doNotUseMachineIfInitFails" not in template:
        template["doNotUseMachineIfInitFails"] = False
        log(f"{name}: doNotUseMachineIfInitFails now defaults to true, set to false as before")
    if "maximumDeploymentSize" not in template:
        template["maximumDeploymentSize"] = 0
        log(f"{name}: maximumDeploymentSize now defaults to 10, set to 0 (no limit) as before")
    if template.get("retentionStrategy") in (None, ""):
        # without one, idle agents were kept
        idle = new_map()
        idle["idle"] = {"idleTerminationMinutes": 0}
        template["retentionStrategy"] = idle
        log(f"{name}: retentionStrategy now defaults to deleting agents idle for 60 minutes, "
            f"set to keep idle agents as before")


def restructure_cloud(cloud, new_map, log):
    if not any(key in cloud for key in RESOURCE_GROUP_SETTINGS):
        return False
    if "resourceGroup" in cloud:
        log(f"{cloud.get('name', '<unnamed>')}: has both resourceGroup and old resource group settings, "
            f"the old ones are dropped")
        replace_settings(cloud, RESOURCE_GROUP_SETTINGS, "resourceGroup", None)
        return True
    # without the type, whichever name is set decides
    if uses_variable(cloud, ["resourceGroupReferenceType"]) or cloud.get("resourceGroupReferenceType") in (None, "") \
            and uses_variable(cloud, ["newResourceGroupName", "existingResourceGroupName"]):
        log(f"{cloud.get('name', '<unnamed>')}: a variable decides the resource group, left unchanged: "
            f"migrate it by hand, see agent-template-migration.md")
        return False
    group = None
    if is_existing(cloud, "resourceGroupReferenceType", "newResourceGroupName", "existingResourceGroupName"):
        group = new_map()
        group["existing"] = {"name": cloud.get("existingResourceGroupName")}
    elif not is_blank(cloud.get("newResourceGroupName")):
        group = new_map()
        group["new"] = {"name": cloud["newResourceGroupName"]}
    replace_settings(cloud, RESOURCE_GROUP_SETTINGS, "resourceGroup", group)
    return True


def find_clouds(data):
    """The Azure VM clouds: jenkins.clouds[].azureVM."""
    jenkins = data.get("jenkins") if isinstance(data, dict) else None
    clouds = jenkins.get("clouds") if isinstance(jenkins, dict) else None
    for cloud in clouds if isinstance(clouds, list) else []:
        azure = cloud.get("azureVM") if isinstance(cloud, dict) else None
        if isinstance(azure, dict):
            yield azure


def find_templates(data):
    """The agent templates of the Azure VM clouds: jenkins.clouds[].azureVM.vmTemplates[]."""
    jenkins = data.get("jenkins") if isinstance(data, dict) else None
    clouds = jenkins.get("clouds") if isinstance(jenkins, dict) else None
    for cloud in clouds if isinstance(clouds, list) else []:
        azure = cloud.get("azureVM") if isinstance(cloud, dict) else None
        templates = azure.get("vmTemplates") if isinstance(azure, dict) else None
        for template in templates if isinstance(templates, list) else []:
            if isinstance(template, dict):
                yield template


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("file", help="JCasC YAML file")
    parser.add_argument("--in-place", action="store_true", help="rewrite the file instead of printing it")
    parser.add_argument("--apply-built-in-image-settings", action="store_true",
                        help="keep settings that built-in images used to ignore (number of executors, "
                             "JVM options, managed identity, ...), so that they start to apply")
    args = parser.parse_args()

    load, dump, new_map = load_yaml()
    with open(args.file, encoding="utf-8") as f:
        data = load(f.read())

    def log(message):
        print(message, file=sys.stderr)

    clouds = sum(restructure_cloud(cloud, new_map, log) for cloud in find_clouds(data))
    migrated = 0
    for template in find_templates(data):
        if is_ambiguous_template(template):
            log(f"{template.get('templateName', '<unnamed>')}: a variable decides the image or storage account, "
                f"left unchanged: migrate it by hand, see agent-template-migration.md")
            continue
        changed = migrate_template(template, new_map, not args.apply_built_in_image_settings, log)
        # before the image settings are moved, which tell what was a built-in image
        if changed or any(key in template for key in IMAGE_SETTINGS):
            keep_old_defaults(template, new_map, log)
        changed = restructure_template(template, new_map, log) or changed
        migrated += changed
    log(f"migrated {clouds} cloud(s) and {migrated} agent template(s)")

    output = dump(data)
    if args.in_place:
        with open(args.file, "w", encoding="utf-8") as f:
            f.write(output)
    else:
        sys.stdout.write(output)


if __name__ == "__main__":
    main()
