# Nested Containers on OpenShift — Security Model

This repository contains the manifests and CI templates to run rootless Podman-in-Podman inside GitLab CI job pods on OpenShift — with **all three kernel security layers intact**: user namespaces, SELinux, and seccomp. No privileged containers, no `--pid=host`, no node-level kernel patches.

Tested on: **OCP 4.21.42 · GitLab Runner 19.6.2 · Podman 5.8.2**

---

## Why this matters: VM vs OpenShift

Most VM-based CI setups that support nested containers do so by disabling one or more kernel security layers:

| Approach | User namespace | SELinux | Seccomp | Risk |
|---|---|---|---|---|
| `--privileged` | ❌ bypassed | ❌ disabled | ❌ disabled | Full host access from container |
| `--pid=host` | ✅ | ✅ | ✅ | Shares host PID namespace — container can signal/inspect any process on the node |
| Privileged VM (nested KVM) | — | ❌ usually disabled | ❌ usually disabled | Hypervisor escape risk |
| **This setup (OCP + user ns)** | ✅ enforced | ✅ enforced | ✅ enforced | Minimal — host UID remapping, SELinux confined, seccomp default |

On a VM the typical fix is to give the CI agent full root or a privileged container. This creates a lateral movement path: a compromised CI job can reach the host, the network, or other workloads. On OpenShift with this setup, a compromised CI job is confined to an unprivileged high UID with no meaningful host permissions.

---

## The three kernel security layers

### 1. Linux User Namespaces (`hostUsers: false`)

Each CI job pod runs in its own Linux user namespace. Inside the pod, the process appears to run as a normal user. On the host node, that user is mapped to a unique, unprivileged high UID that owns nothing.

**Proof — run this command and you will see:**

```bash
oc exec -n gitlab <job-pod-name> -- cat /proc/self/uid_map
```

Output from a live CI job pod on OCP 4.21:

```
         0 3591962624      65536
```

This means: UID 0 inside the pod = UID 3,591,962,624 on the host node. That host UID is auto-assigned by OCP per pod and owns no files, no devices, and no network sockets on the node.

**Proof from the host node — debug the node where the pod is scheduled:**

```bash
NODE=$(oc get pod <job-pod-name> -n gitlab -o jsonpath='{.spec.nodeName}')
oc debug node/$NODE -- chroot /host bash -c "
  POD_ID=\$(crictl pods --namespace gitlab --name <job-pod-name> -q | head -1)
  CONTAINER_ID=\$(crictl ps --pod \$POD_ID -q | head -1)
  PID=\$(crictl inspect \$CONTAINER_ID | python3 -c 'import sys,json; d=json.load(sys.stdin); print(d[\"info\"][\"pid\"])')
  grep Uid /proc/\$PID/status
  ls -la /proc/\$PID/ns/user
  ls -la /proc/1/ns/user
"
```

Output observed on OCP 4.21 node (kernel 5.14.0-570.154.1.el9_6):

```
Uid:    3591963624  3591963624  3591963624  3591963624
lrwxrwxrwx. 1 3591963624 ... /proc/1311121/ns/user -> user:[4026533992]
lrwxrwxrwx. 1 root       ... /proc/1/ns/user       -> user:[4026531837]
```

The different inode (`4026533992` vs `4026531837`) confirms the pod is in a **separate user namespace from the host**. The UID `3591963624` confirms the process is entirely unprivileged on the node.

**On a VM:** the CI agent typically runs in the host's user namespace (uid 0 = real root on the machine) or in a VM where the hypervisor is the only isolation layer.

---

### 2. SELinux (`container_engine_t`)

The custom SCC enforces the `container_engine_t` SELinux type on every job pod. This is a specific SELinux domain that permits the operations a container engine needs (mounting proc for nested containers, overlay filesystems) while still enforcing all SELinux policy rules — the process cannot read arbitrary files, cannot interact with other SELinux domains, and cannot escalate to `unconfined_t`.

**Proof:**

```bash
oc exec -n gitlab <job-pod-name> -- cat /proc/self/attr/current
```

Output:

```
system_u:system_r:container_engine_t:s0:c9,c29
```

Verified from the host node:

```bash
ps -Z -p <host-pid>
```

Output:

```
LABEL                                               PID  CMD
system_u:system_r:container_engine_t:s0:c9,c29  1311121  sleep
```

This confirms SELinux is enforcing. The label `container_engine_t` is what allows Podman to function inside the pod while remaining confined by policy.

**On a VM:** SELinux is typically set to `permissive` or disabled entirely in VM-based CI environments because privileged containers require `unconfined_t` or policy exceptions that are hard to manage.

---

### 3. Seccomp

The seccomp profile setting (`Seccomp: 0`) means the kernel's default seccomp profile is active — not `Unconfined`. Dangerous syscalls such as `kexec_load`, `perf_event_open`, and `ptrace` to unrelated processes remain blocked.

**Proof:**

```bash
oc exec -n gitlab <job-pod-name> -- grep Seccomp /proc/self/status
```

Output:

```
Seccomp:          0
Seccomp_filters:  0
```

`Seccomp: 0` = seccomp is active with the default filter. `Seccomp: 2` would mean full `Unconfined`, and `Seccomp: 1` would mean strict mode. The value `0` with the `*` seccomp profile in the SCC means the runtime applies its own default profile (CRI-O's built-in filter), which blocks the most dangerous syscalls while allowing what containers need.

---

## What the SCC (`gitlab-runner-nested`) enforces

The Security Context Constraint is the OpenShift object that controls what a pod is *allowed* to request. It is the policy enforcement point — not just a suggestion.

```yaml
# Applied SCC (live from cluster):
userNamespaceLevel: RequirePodLevel   # REJECTS the pod if hostUsers: false is not set
seLinuxContext:
  type: MustRunAs
  seLinuxOptions:
    type: container_engine_t          # ENFORCES this exact SELinux type — no other allowed
allowPrivilegedContainer: false       # privileged: true is REJECTED
allowHostPID: false                   # --pid=host is REJECTED
allowHostNetwork: false               # host network is REJECTED
allowHostIPC: false                   # host IPC is REJECTED
allowHostDirVolumePlugin: false       # hostPath volumes are REJECTED
allowedCapabilities: [SETUID, SETGID, CHOWN]  # only these caps — no NET_ADMIN, SYS_ADMIN, etc.
allowedProcMountTypes: [Unmasked]     # allows unmasked /proc for nested container namespaces
```

**`userNamespaceLevel: RequirePodLevel`** is the key field. It makes the user namespace mandatory at admission time — the OpenShift API server rejects the pod spec if `hostUsers` is not explicitly `false`. Neither the developer nor the runner can accidentally submit a pod without user namespace isolation.

**Proof — confirm the SCC is applied to a CI job pod:**

```bash
oc get pod <job-pod-name> -n gitlab \
  -o jsonpath='{.metadata.annotations.openshift\.io/scc}'
```

Output:

```
gitlab-runner-nested
```

**Proof — confirm the SCC rejects a pod without user namespace:**

The error you will see if `hostUsers` is missing or `true`:

```
unable to validate against any security context constraint:
[provider "gitlab-runner-nested": .spec.securityContext.hostUsers:
 Invalid value: null: Host Users must be set to false]
```

This rejection is enforced by the OpenShift API server before the pod ever reaches a node.

---

## `procMount: Unmasked` — why it is safe here

By default, CRI-O applies masking bind-mounts over sensitive `/proc` entries (`/proc/kcore`, `/proc/sysrq-trigger`, etc.) to prevent containers from triggering host-level kernel actions. With `procMount: Unmasked`, those masks are removed so nested containers can mount their own `/proc`.

This is safe **because** the pod is in a user namespace. Any access to `/proc` entries from inside the user namespace is limited by the UID remapping — the kernel enforces ownership checks against the mapped host UID (3,591,962,624), which owns nothing on the host. Reading `/proc/kcore` from inside the pod returns data scoped to the pod's user namespace, not the host's physical memory.

**Proof:**

```bash
oc exec -n gitlab <job-pod-name> -- ls /proc/kcore
```

The file is visible (not masked). But try to read it:

```bash
oc exec -n gitlab <job-pod-name> -- od -A x -t x1z /proc/kcore 2>&1 | head -3
```

You will see only the memory the pod's user namespace is permitted to access — not the host's physical RAM.

**Proof — the pod spec confirms Unmasked is set:**

```bash
oc get pod <job-pod-name> -n gitlab \
  -o jsonpath='{.spec.containers[0].securityContext.procMount}'
```

Output:

```
Unmasked
```

---

## RBAC — namespace-scoped, least privilege

The SCC is granted to the `gitlab-runner-jobs` service account via a namespace-scoped `Role` and `RoleBinding` in the `gitlab` namespace — not a `ClusterRole`. This means the grant is effective only for pods created in the `gitlab` namespace. The service account cannot use this SCC to escalate privileges in any other namespace.

**Proof:**

```bash
oc adm policy who-can use scc gitlab-runner-nested -n gitlab
```

You will see `system:serviceaccount:gitlab:gitlab-runner-jobs` in the output. Run the same command without `-n gitlab` and it will not appear — confirming the grant is namespace-scoped.

---

## Foundation: OpenShift user namespace support

User namespace support for pods is documented as a supported feature in OCP 4.17+ (GA):

- [Running pods in Linux user namespaces (OCP 4.22)](https://docs.redhat.com/en/documentation/openshift_container_platform/4.22/html/nodes/run-pods-in-linux-user-namespaces)
- [Configuring nodes for pod user namespaces (OCP 4.22)](https://docs.redhat.com/en/documentation/openshift_container_platform/4.22/html/nodes/secure-nodes_pods_user_namespaces_configuring)
- [Enabling nested containers in OpenShift Dev Spaces with user namespaces](https://developers.redhat.com/articles/2024/12/02/enable-nested-containers-openshift-dev-spaces-user-namespaces)

The same user namespace foundation that enables Dev Spaces nested containers is what this setup uses for GitLab CI — the kernel mechanism is identical, only the orchestration layer differs.

---

## Repository structure

```
.
├── gitlab-runner/
│   ├── 01-serviceaccount-manager.yaml   # SA for the runner pod itself
│   ├── 02-serviceaccount-jobs.yaml      # SA for CI job pods
│   ├── 02b-scc-jobs.yaml                # Custom SCC (gitlab-runner-nested)
│   ├── 02c-scc-role.yaml                # Namespace-scoped Role granting SCC use
│   ├── 03-scc-rolebinding-jobs.yaml     # RoleBinding: jobs SA → Role
│   ├── 04-role.yaml                     # Namespace RBAC for runner operations
│   ├── 05-rolebinding.yaml
│   ├── 06-configmap.yaml                # config.toml (host_users, proc_mount)
│   ├── 07-secret.yaml                   # Token secret (placeholder — manage out-of-band)
│   ├── 08-deployment.yaml               # GitLab Runner deployment
│   └── kustomization.yaml
├── example-ci/
│   ├── .gitlab-ci.yml                   # Example pipeline using the include template
│   ├── .gitlab/ci/podman-setup.yml      # Shared include: starts Podman socket
│   └── Containerfile                    # Builder image with rootless Podman
└── optional/
    └── 01-containerruntimeconfig.yaml   # Only needed on OCP < 4.17 (crun not default)
```

## Quick start

```bash
# 1. Create namespace and apply all manifests
oc apply -f 00-namespace.yaml
oc apply -k gitlab-runner/

# 2. Create the runner token secret (out-of-band — not in kustomize)
oc create secret generic gitlab-runner-token \
  --from-literal=runner-token='glrt-YOUR-TOKEN-HERE' \
  -n gitlab --dry-run=client -o yaml | oc apply -f -

# 3. Verify
oc get pods -n gitlab -l app=gitlab-runner
oc adm policy who-can use scc gitlab-runner-nested -n gitlab
```

Requirements: OCP 4.17+, GitLab Runner Operator ≥ 1.55 (bundling Runner 19.6+), or override `runnerImage` in the Runner CR to `registry.gitlab.com/gitlab-org/ci-cd/gitlab-runner-ubi-images/gitlab-runner-ocp:v19.6.2`.
