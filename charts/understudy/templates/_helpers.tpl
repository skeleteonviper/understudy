{{/* Chart name, truncated to the 63 characters Kubernetes allows in names. */}}
{{- define "understudy.name" -}}
{{- default .Chart.Name .Values.nameOverride | trunc 63 | trimSuffix "-" }}
{{- end }}

{{/* Fully qualified app name: the release name, plus the chart name unless the release already contains it. */}}
{{- define "understudy.fullname" -}}
{{- if .Values.fullnameOverride }}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- $name := default .Chart.Name .Values.nameOverride }}
{{- if contains $name .Release.Name }}
{{- .Release.Name | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}
{{- end }}

{{- define "understudy.chart" -}}
{{- printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" }}
{{- end }}

{{- define "understudy.selectorLabels" -}}
app.kubernetes.io/name: {{ include "understudy.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end }}

{{- define "understudy.labels" -}}
helm.sh/chart: {{ include "understudy.chart" . }}
{{ include "understudy.selectorLabels" . }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
app.kubernetes.io/part-of: understudy
{{- end }}

{{- define "understudy.serviceAccountName" -}}
{{- if .Values.serviceAccount.create }}
{{- default (include "understudy.fullname" .) .Values.serviceAccount.name }}
{{- else }}
{{- default "default" .Values.serviceAccount.name }}
{{- end }}
{{- end }}

{{- define "understudy.image" -}}
{{- printf "%s:%s" .Values.image.repository (.Values.image.tag | default .Chart.AppVersion) }}
{{- end }}

{{/* The Secret every sensitive value is read from: the user's own, or the one this chart creates. */}}
{{- define "understudy.secretName" -}}
{{- .Values.secrets.existingSecret | default (include "understudy.fullname" .) }}
{{- end }}

{{/*
The extra application.yaml: .Values.config, with .Values.tasks as understudy.tasks when given.
Empty when there is nothing to add, so no Secret for it is rendered.
*/}}
{{- define "understudy.config" -}}
{{- $config := deepCopy .Values.config }}
{{- if .Values.tasks }}
{{- $understudy := get $config "understudy" | default dict }}
{{- $_ := set $understudy "tasks" .Values.tasks }}
{{- $_ := set $config "understudy" $understudy }}
{{- end }}
{{- if $config }}
{{- toYaml $config }}
{{- end }}
{{- end }}

{{/* Stops the install with a clear message instead of starting pods that cannot work. */}}
{{- define "understudy.validate" -}}
{{- if not .Values.database.url }}
{{- fail "database.url is required: the JDBC URL of the PostgreSQL database, e.g. jdbc:postgresql://postgres:5432/understudy" }}
{{- end }}
{{- if not .Values.secrets.existingSecret }}
{{- if not .Values.database.password }}
{{- fail "database.password is required (or set secrets.existingSecret)" }}
{{- end }}
{{- if not .Values.auth.password }}
{{- fail "auth.password is required: the password of Understudy's own API and dashboard (or set secrets.existingSecret)" }}
{{- end }}
{{- if and (eq .Values.camunda.auth.method "basic") (not .Values.camunda.auth.password) }}
{{- fail "camunda.auth.password is required with camunda.auth.method=basic (or set secrets.existingSecret)" }}
{{- end }}
{{- if and (eq .Values.camunda.auth.method "oidc") (not .Values.camunda.auth.clientSecret) }}
{{- fail "camunda.auth.clientSecret is required with camunda.auth.method=oidc (or set secrets.existingSecret)" }}
{{- end }}
{{- end }}
{{- if and (eq .Values.camunda.auth.method "basic") (not .Values.camunda.auth.username) }}
{{- fail "camunda.auth.username is required with camunda.auth.method=basic" }}
{{- end }}
{{- if and (eq .Values.camunda.auth.method "oidc") (not .Values.camunda.auth.clientId) }}
{{- fail "camunda.auth.clientId is required with camunda.auth.method=oidc" }}
{{- end }}
{{- if and (eq .Values.camunda.mode "saas") (or (not .Values.camunda.cloud.clusterId) (not .Values.camunda.cloud.region)) }}
{{- fail "camunda.cloud.clusterId and camunda.cloud.region are required with camunda.mode=saas" }}
{{- end }}
{{- end }}
