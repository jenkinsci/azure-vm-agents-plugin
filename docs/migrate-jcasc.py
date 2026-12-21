#!/usr/bin/env python3
"""
Migrates Configuration as Code (JCasC) YAML for the Azure VM Agents plugin to the agent template format
introduced by the agent template redesign, where operating system specific settings moved under
`operatingSystem`.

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

    migrated = sum(migrate_template(t, new_map, not args.apply_built_in_image_settings, log)
                   for t in find_templates(data))
    log(f"migrated {migrated} agent template(s)")

    output = dump(data)
    if args.in_place:
        with open(args.file, "w", encoding="utf-8") as f:
            f.write(output)
    else:
        sys.stdout.write(output)


if __name__ == "__main__":
    main()
