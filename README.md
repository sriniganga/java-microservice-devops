# Java Microservice — End-to-End DevOps Pipeline

A complete, working sample project that takes a Spring Boot microservice (`order-service`) from **git commit → build → test → SonarQube quality gate → Docker image → Trivy scan → push → GitOps deploy to Kubernetes (HA) with ArgoCD + Helm → monitoring with Prometheus + Grafana**.

## Architecture

```
 Developer
    │ git push
    ▼
 GitHub ──► GitHub Actions
              │ 1. mvn build + unit tests (JaCoCo coverage)
              │ 2. SonarQube scan + Quality Gate (fails pipeline if gate fails)
              │ 3. docker build (multi-stage, non-root)
              │ 4. Trivy image scan (fails on HIGH/CRITICAL CVEs)
              │ 5. docker push (Docker Hub)
              │ 6. bump image tag in helm/order-service/values.yaml → git push
              ▼
          ArgoCD (watches the repo)
              │ auto-sync + self-heal
              ▼
     EKS cluster (Terraform-provisioned, 3 AZs)
       order-service: 3–10 replicas, HPA, PDB,
       pod anti-affinity, zone spread, rolling updates
              │ /actuator/prometheus
              ▼
     Prometheus ──► Grafana dashboards + alert rules
```

## Repository layout

```
├── src/                          # Spring Boot app (REST API + tests)
├── pom.xml                       # Maven + JaCoCo + Sonar properties
├── Dockerfile                    # Multi-stage, non-root, healthcheck
├── sonar-project.properties
├── .github/workflows/ci-cd.yml   # The full pipeline
├── terraform/                    # EKS cluster + VPC across 3 AZs
├── ansible/
│   ├── setup-sonarqube.yml       # SonarQube + Postgres on a VM via Docker
│   └── install-cluster-tools.yml # ArgoCD, ingress-nginx, kube-prometheus-stack
├── helm/order-service/           # HA chart: HPA, PDB, anti-affinity, probes
├── argocd/application.yaml       # GitOps Application (auto-sync, self-heal)
└── monitoring/
    ├── grafana/order-service-dashboard.json
    └── alert-rules.yaml          # PrometheusRule (pods down, error rate, latency)
```

---

# 10-Hour Implementation Plan

## Prerequisites (before the clock starts)
- AWS account with admin access, AWS CLI configured (`aws configure`)
- GitHub account + Docker Hub account
- Installed locally: `git`, `java 17`, `maven`, `docker`, `terraform`, `ansible`, `kubectl`, `helm`, `awscli`
- Note: EKS costs money (~$0.10/hr control plane + 3× t3.medium). Delete everything at the end (`terraform destroy`).

---

## Hour 0–1: Local build and run (Git + Maven + Docker)

1. Create a GitHub repo `java-microservice-devops`, copy this project in, and push:
   ```bash
   git init && git add . && git commit -m "initial commit"
   git branch -M main
   git remote add origin https://github.com/YOUR_USER/java-microservice-devops.git
   git push -u origin main
   ```
2. Build and test locally:
   ```bash
   mvn clean verify        # compiles, runs tests, generates JaCoCo report
   mvn spring-boot:run     # then: curl localhost:8080/api/orders
   curl localhost:8080/actuator/health
   curl localhost:8080/actuator/prometheus | head
   ```
3. Build and run the container:
   ```bash
   docker build -t order-service:local .
   docker run -p 8080:8080 order-service:local
   ```

**Checkpoint:** API answers on `:8080`, tests pass, container runs as non-root.

---

## Hour 1–2: SonarQube (Ansible-provisioned)

1. Launch a small Ubuntu VM (t3.medium, port 9000 + 22 open) — or run SonarQube locally with the same Docker commands.
2. Edit `ansible/inventory.ini` with the VM IP/key, then:
   ```bash
   ansible-galaxy collection install community.docker kubernetes.core
   ansible-playbook -i ansible/inventory.ini ansible/setup-sonarqube.yml
   ```
3. Open `http://VM_IP:9000` (admin/admin → change password).
4. Create project `order-service` (manually), generate a **token** (My Account → Security).
5. Verify a local scan works:
   ```bash
   mvn verify sonar:sonar -Dsonar.host.url=http://VM_IP:9000 -Dsonar.token=YOUR_TOKEN
   ```
6. Optionally set a Quality Gate (e.g. coverage ≥ 60%, 0 new bugs) in the SonarQube UI.

**Checkpoint:** Analysis visible in SonarQube dashboard with coverage numbers.

---

## Hour 2–3: Wire up GitHub Actions (CI: build → test → sonar → image → Trivy → push)

1. In the GitHub repo → Settings → Secrets and variables → Actions, add:
   | Secret | Value |
   |---|---|
   | `SONAR_HOST_URL` | `http://VM_IP:9000` |
   | `SONAR_TOKEN` | token from Hour 1 |
   | `DOCKERHUB_USERNAME` | your Docker Hub user |
   | `DOCKERHUB_TOKEN` | Docker Hub access token (hub.docker.com → Account Settings → Security) |
2. Edit `helm/order-service/values.yaml` → set `image.repository` to `YOUR_DOCKERHUB_USER/order-service`.
3. Edit `argocd/application.yaml` → set your repo URL.
4. Commit and push. Watch the **Actions** tab:
   - `build-and-test` job: Maven build, tests, SonarQube gate
   - `docker-build-scan-push` job: image build, Trivy gate (fails on HIGH/CRITICAL), push, Helm values bump
5. Trivy results also appear in the repo's **Security → Code scanning** tab.

**Checkpoint:** Green pipeline; image tagged with the short commit SHA on Docker Hub; a bot commit updated `values.yaml`.

---

## Hour 3–5: Provision EKS with Terraform

```bash
cd terraform
terraform init
terraform plan
terraform apply          # ~15–20 min
aws eks update-kubeconfig --region ap-south-1 --name devops-demo-eks
kubectl get nodes        # expect 3 nodes across 3 AZs
```

HA design baked in:
- VPC + subnets across **3 availability zones**
- Managed node group `min_size = 3` (one node per AZ)
- `metrics-server` addon enabled (required by the HPA)

**Checkpoint:** `kubectl get nodes` shows 3 Ready nodes.

---

## Hour 5–6: Install cluster tooling (Ansible → ArgoCD, ingress, monitoring)

```bash
ansible-playbook -i ansible/inventory.ini ansible/install-cluster-tools.yml
```
This installs ArgoCD, ingress-nginx, and kube-prometheus-stack via Helm, and registers the `order-service` ArgoCD Application.

Access ArgoCD:
```bash
kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}' | base64 -d; echo
kubectl -n argocd port-forward svc/argocd-server 8443:443
# open https://localhost:8443  (user: admin)
```

**Checkpoint:** ArgoCD UI shows `order-service` app **Synced / Healthy**; `kubectl -n order-service get pods` shows 3 pods on different nodes.

---

## Hour 6–7: Verify HA deployment (Helm + Kubernetes)

```bash
kubectl -n order-service get deploy,pods,svc,hpa,pdb -o wide
kubectl -n order-service port-forward svc/order-service 8080:80
curl localhost:8080/api/orders
```

Prove high availability:
```bash
# 1. Kill a pod — traffic keeps flowing, replacement is scheduled
kubectl -n order-service delete pod -l app.kubernetes.io/name=order-service --field-selector status.phase=Running --wait=false

# 2. Zero-downtime rollout (maxUnavailable: 0)
kubectl -n order-service rollout status deploy/order-service

# 3. Autoscaling under load
kubectl run load --rm -it --image=busybox -- /bin/sh -c \
  "while true; do wget -qO- http://order-service.order-service.svc/api/orders >/dev/null; done"
kubectl -n order-service get hpa -w   # replicas climb from 3 toward 10

# 4. Self-heal demo: manually scale down, ArgoCD reverts it
kubectl -n order-service scale deploy/order-service --replicas=1
# within seconds ArgoCD restores the desired state from git
```

---

## Hour 7–8: Full GitOps loop (the payoff)

1. Change something visible, e.g. add a field in `Order.java` or a new endpoint.
2. `git commit && git push`.
3. Watch: Actions pipeline runs → Sonar gate → Trivy gate → new image `abc1234` pushed → bot commit bumps `values.yaml` → ArgoCD detects the diff → rolling update with zero downtime.
4. `kubectl -n order-service get pods -w` shows new pods surging in one at a time.

**Checkpoint:** commit-to-production without touching kubectl.

---

## Hour 8–9: Monitoring (Prometheus + Grafana)

1. The Helm chart already ships a `ServiceMonitor`, so Prometheus scrapes `/actuator/prometheus` automatically. Verify:
   ```bash
   kubectl -n monitoring port-forward svc/kube-prometheus-stack-prometheus 9090
   # Prometheus UI → Status → Targets → look for order-service, state UP
   ```
2. Apply alert rules:
   ```bash
   kubectl apply -f monitoring/alert-rules.yaml
   ```
3. Grafana:
   ```bash
   kubectl -n monitoring port-forward svc/kube-prometheus-stack-grafana 3000:80
   # login admin / ChangeMe123!
   ```
   Import `monitoring/grafana/order-service-dashboard.json` (Dashboards → New → Import). Panels: request rate, P95 latency, 5xx error rate, JVM heap, running pods, CPU per pod.
4. Generate traffic (the busybox loop from Hour 6) and watch the dashboard move. Kill pods and watch the `OrderServiceDown` alert fire in Prometheus → Alerts.

---

## Hour 9–10: Hardening, docs, teardown

- Point `orders.example.com` (or use `nip.io`) at the ingress-nginx LoadBalancer to serve the app publicly.
- Screenshot the pipeline, ArgoCD, and Grafana for your portfolio/interview.
- **Tear down to stop billing:**
  ```bash
  helm -n monitoring uninstall kube-prometheus-stack
  helm -n ingress-nginx uninstall ingress-nginx   # deletes the AWS LB first
  cd terraform && terraform destroy
  ```
  Also terminate the SonarQube VM.

---

## No AWS budget? Do it all locally
Everything except Terraform works on a laptop:
```bash
minikube start --nodes 3 --cpus 4 --memory 8192
minikube addons enable metrics-server ingress
```
Then run `ansible/install-cluster-tools.yml` against minikube and follow Hours 5–9 unchanged. Run SonarQube in local Docker instead of a VM.

## Common issues
| Symptom | Fix |
|---|---|
| Sonar step fails with 401 | Regenerate `SONAR_TOKEN`, check `SONAR_HOST_URL` has no trailing slash |
| Trivy fails the build | Good — it found HIGH/CRITICAL CVEs. Bump base image, or temporarily use a `.trivyignore` |
| HPA shows `<unknown>` targets | metrics-server not running (`kubectl top pods` should work) |
| ArgoCD `OutOfSync` forever | repoURL wrong in `argocd/application.yaml`, or repo is private (add repo creds in ArgoCD Settings) |
| ServiceMonitor not scraped | label `release: kube-prometheus-stack` must match your Helm release name |
| Bot commit loops the pipeline | the `[skip ci]` in the commit message prevents this — keep it |
