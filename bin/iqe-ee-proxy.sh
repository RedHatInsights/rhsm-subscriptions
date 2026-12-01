#!/bin/bash
umask 077
TMP_DIR=$(mktemp -d)
if [[ -z "$TMP_DIR" || ! -d "$TMP_DIR" || -L "$TMP_DIR" ]]; then
  echo "Unable to create a safe temporary directory." >&2
  exit 1
fi
PORT_FORWARD_ENTRIES=()
LAST_PORT_FORWARD_PID=
SESSION_ID=${TMP_DIR##*/}

start_port_forward() {
  "$@" &
  local pid=$!
  local expected_command="$*"
  local start_time
  local command
  local entry

  LAST_PORT_FORWARD_PID=$pid

  for _ in {1..20}; do
    start_time=$(process_start_time "$pid")
    command=$(process_command "$pid")
    if [[ -n "$start_time" ]] && command_matches_expected "$command" "$expected_command"; then
      break
    fi
    sleep 0.05
  done

  if [[ -z "$start_time" ]] || ! command_matches_expected "$command" "$expected_command"; then
    kill "$pid" 2>/dev/null || true
    wait "$pid" 2>/dev/null || true
    return 0
  fi

  entry="${pid}"$'\t'"${start_time}"$'\t'"${command}"
  PORT_FORWARD_ENTRIES+=("$entry")
  printf '%s\n' "$entry" >> "$SESSION_PID_FILE"
}

echo "    {
      auto_https off
      debug
    }
    " >> "$TMP_DIR/Caddyfile"

NAMESPACE=$(oc project -q)
STATE_DIR="${TMPDIR:-/tmp}/iqe-ee-proxy-$(id -u)-${NAMESPACE}"
OWNER_FILE="${STATE_DIR}/owner"
SESSION_PID_FILE="${STATE_DIR}/${SESSION_ID}.pids"
LEGACY_PID_FILE="${STATE_DIR}/legacy.pids"
LAUNCH_LOCK_FILE="${STATE_DIR}/launch.lock"
LAUNCH_LOCK_PENDING="pending"
LAUNCH_LOCK_HELD=0
HOSTS_MARKER="#===== NAMESPACE ${NAMESPACE} ====="
HOSTS_BLOCK="$TMP_DIR/hosts.block"
HOSTS_UPDATED="$TMP_DIR/hosts.updated"

state_directory_metadata() {
  case "$(uname -s)" in
    Darwin)
      stat -f '%u %Lp' "$STATE_DIR" 2>/dev/null
      ;;
    *)
      stat -c '%u %a' "$STATE_DIR" 2>/dev/null
      ;;
  esac
}

state_directory_is_safe() {
  local metadata
  local owner
  local mode

  [[ -d "$STATE_DIR" && ! -L "$STATE_DIR" ]] || return 1
  metadata=$(state_directory_metadata)
  read -r owner mode <<< "$metadata"
  [[ "$owner" == "$(id -u)" && "$mode" == "700" ]]
}

state_file_is_safe() {
  state_directory_is_safe || return 1
  [[ -f "$1" && ! -L "$1" ]]
}

prepare_state_directory() {
  if [[ -e "$STATE_DIR" && ! -d "$STATE_DIR" || -L "$STATE_DIR" ]]; then
    echo "Refusing to use unsafe proxy state path: $STATE_DIR" >&2
    return 1
  fi

  if [[ ! -e "$STATE_DIR" ]]; then
    mkdir -m 700 "$STATE_DIR" 2>/dev/null || {
      echo "Unable to create proxy state directory: $STATE_DIR" >&2
      return 1
    }
  elif ! state_directory_is_safe; then
    echo "Refusing to use proxy state directory with unsafe ownership or permissions: $STATE_DIR" >&2
    return 1
  fi

  if ! state_directory_is_safe; then
    echo "Refusing to use proxy state directory with unsafe ownership or permissions: $STATE_DIR" >&2
    return 1
  fi
}

process_start_time() {
  ps -p "$1" -o lstart= 2>/dev/null | sed 's/^[[:space:]]*//'
}

process_command() {
  ps -p "$1" -o command= 2>/dev/null | sed 's/^[[:space:]]*//'
}

command_matches_expected() {
  local command=$1
  local expected_command=$2

  [[ "$command" == "$expected_command" || "$command" == */"$expected_command" ]]
}

process_identity_matches() {
  local pid=$1
  local expected_start_time=$2
  local expected_command=$3

  [[ "$pid" =~ ^[0-9]+$ && -n "$expected_start_time" && -n "$expected_command" ]] || return 1
  [[ "$(process_start_time "$pid")" == "$expected_start_time" ]] || return 1
  [[ "$(process_command "$pid")" == "$expected_command" ]]
}

acquire_launch_lock() {
  local attempts=0
  local lock_tmp="${LAUNCH_LOCK_FILE}.${SESSION_ID}.tmp"
  local lock_session
  local lock_pid
  local lock_start_time
  local lock_command

  while ! (set -o noclobber; : > "$LAUNCH_LOCK_FILE") 2>/dev/null; do
    if ! state_file_is_safe "$LAUNCH_LOCK_FILE"; then
      echo "Refusing to use unsafe launch-lock path: $LAUNCH_LOCK_FILE" >&2
      return 1
    fi

    IFS=$'\t' read -r lock_session lock_pid lock_start_time lock_command < "$LAUNCH_LOCK_FILE"
    if [[ "$lock_session" == "$LAUNCH_LOCK_PENDING" || -z "$lock_session" ]]; then
      :
    elif ! process_identity_matches "$lock_pid" "$lock_start_time" "$lock_command"; then
      rm -f "$LAUNCH_LOCK_FILE"
      continue
    else
      attempts=$((attempts + 1))
      if (( attempts >= 100 )); then
        echo "Another proxy launch is already claiming this namespace." >&2
        return 1
      fi
      sleep 0.1
      continue
    fi

    attempts=$((attempts + 1))
    if (( attempts >= 100 )); then
      rm -f "$LAUNCH_LOCK_FILE"
      continue
    fi
    sleep 0.1
  done

  LAUNCH_LOCK_HELD=1
  printf '%s\n' "$LAUNCH_LOCK_PENDING" > "$LAUNCH_LOCK_FILE" || {
    rm -f "$LAUNCH_LOCK_FILE"
    return 1
  }
  printf '%s\t%s\t%s\t%s\n' "$SESSION_ID" "$$" "$SESSION_START_TIME" "$SESSION_COMMAND" > "$lock_tmp" || {
    rm -f "$lock_tmp" "$LAUNCH_LOCK_FILE"
    return 1
  }
  if ! mv -f "$lock_tmp" "$LAUNCH_LOCK_FILE"; then
    rm -f "$lock_tmp" "$LAUNCH_LOCK_FILE"
    return 1
  fi
}

release_launch_lock() {
  if [[ "$LAUNCH_LOCK_HELD" == 1 ]]; then
    if state_directory_is_safe && [[ -f "$LAUNCH_LOCK_FILE" && ! -L "$LAUNCH_LOCK_FILE" ]]; then
      rm -f "$LAUNCH_LOCK_FILE"
    fi
  fi
  LAUNCH_LOCK_HELD=0
}

stop_port_forward_entry() {
  local entry=$1
  local pid
  local expected_start_time
  local expected_command

  IFS=$'\t' read -r pid expected_start_time expected_command <<< "$entry"
  process_identity_matches "$pid" "$expected_start_time" "$expected_command" || return 0

  kill "$pid" 2>/dev/null || return 0
  for _ in {1..20}; do
    process_identity_matches "$pid" "$expected_start_time" "$expected_command" || return 0
    sleep 0.1
  done
  if process_identity_matches "$pid" "$expected_start_time" "$expected_command"; then
    kill -KILL "$pid" 2>/dev/null || true
  fi
}

stop_saved_port_forwards() {
  local pid_file=$1
  local entry

  state_file_is_safe "$pid_file" || return 0
  while IFS= read -r entry; do
    [[ -n "$entry" ]] && stop_port_forward_entry "$entry"
  done < "$pid_file"
}

discard_legacy_pid_file() {
  state_directory_is_safe || return 0
  if [[ -s "$LEGACY_PID_FILE" ]]; then
    echo "Ignoring unverified legacy port-forward PID file: $LEGACY_PID_FILE" >&2
  fi
  rm -f "$LEGACY_PID_FILE"
}

stop_previous_session() {
  local previous_session
  local previous_pid
  local previous_start_time
  local previous_command
  local previous_pid_file

  if ! state_directory_is_safe; then
    return 1
  fi
  if ! state_file_is_safe "$OWNER_FILE"; then
    discard_legacy_pid_file
    return 0
  fi
  IFS=$'\t' read -r previous_session previous_pid previous_start_time previous_command < "$OWNER_FILE"
  if [[ -z "$previous_session" || ! "$previous_session" =~ ^[[:alnum:]_.-]+$ ]]; then
    discard_legacy_pid_file
    return 0
  fi

  previous_pid_file="${STATE_DIR}/${previous_session}.pids"
  stop_saved_port_forwards "$previous_pid_file"

  if process_identity_matches "$previous_pid" "$previous_start_time" "$previous_command"; then
    kill -TERM "$previous_pid" 2>/dev/null || true
    for _ in {1..100}; do
      process_identity_matches "$previous_pid" "$previous_start_time" "$previous_command" || break
      sleep 0.1
    done
    if process_identity_matches "$previous_pid" "$previous_start_time" "$previous_command"; then
      kill -KILL "$previous_pid" 2>/dev/null || true
    fi
  fi

  rm -f "$previous_pid_file"
  discard_legacy_pid_file
}

remove_namespace_hosts_block() {
  update_hosts_file ""
}

build_hosts_block() {
  {
    printf '%s\n' "$HOSTS_MARKER"
    for line in $SERVICES; do
      service=$(echo "$line" | awk -F ";" '{ print $1 }')
      if [[ "$service" == *-featureflags || "$service" == "swatch-database-db" ]]; then
        hosts_line="::1 $service $service.$NAMESPACE.svc"
      else
        hosts_line="127.0.0.1 $service $service.$NAMESPACE.svc"
      fi
      printf '%s\n' "$hosts_line"
    done
    pod_line="127.0.0.1 $podname.$hostname $podname.$hostname.$NAMESPACE.svc"
    printf '%s\n' "$pod_line"
    printf '%s\n' "$HOSTS_MARKER"
  } > "$HOSTS_BLOCK"
}

update_hosts_file() {
  local replacement_block=$1

  if ! awk -v marker="$HOSTS_MARKER" -v replacement="$replacement_block" '
    function clear_buffer(    i) {
      for (i = 1; i <= buffer_count; i++) {
        delete buffer[i]
      }
      buffer_count = 0
    }
    function flush_buffer(    i) {
      for (i = 1; i <= buffer_count; i++) {
        print buffer[i]
      }
      clear_buffer()
    }
    function print_replacement(    line) {
      if (replacement == "") {
        return
      }
      while ((getline line < replacement) > 0) {
        print line
      }
      close(replacement)
    }
    $0 == marker {
      if (!in_block) {
        in_block = 1
        buffer[++buffer_count] = $0
        next
      }
      if (!published) {
        print_replacement()
        published = 1
      }
      in_block = 0
      clear_buffer()
      next
    }
    in_block {
      buffer[++buffer_count] = $0
      next
    }
    { print }
    END {
      if (in_block) {
        flush_buffer()
        exit 2
      }
      if (!published) {
        print_replacement()
      }
    }
  ' /etc/hosts > "$HOSTS_UPDATED"; then
    echo "Refusing to update /etc/hosts because the namespace marker is incomplete." >&2
    return 1
  fi

  sudo sh -c '
    source_file=$1
    target_file=/etc/hosts
    temp_file=$(mktemp "${target_file}.iqe-ee-proxy.XXXXXX") || exit 1
    cleanup() { rm -f "$temp_file"; }
    trap cleanup EXIT
    cat "$source_file" > "$temp_file" || exit 1
    chmod 644 "$temp_file" || exit 1
    mv "$temp_file" "$target_file" || exit 1
    trap - EXIT
  ' sh "$HOSTS_UPDATED"
}

session_owns_shared_resources() {
  local owner_session
  local owner_pid
  local owner_start_time
  local owner_command

  state_file_is_safe "$OWNER_FILE" || return 1
  IFS=$'\t' read -r owner_session owner_pid owner_start_time owner_command < "$OWNER_FILE"
  [[ "$owner_session" == "$SESSION_ID" && "$owner_pid" == "$$" && "$owner_start_time" == "$SESSION_START_TIME" && "$owner_command" == "$SESSION_COMMAND" ]]
}

write_session_owner() {
  local owner_tmp="${OWNER_FILE}.${SESSION_ID}.tmp"

  state_directory_is_safe || return 1
  printf '%s\t%s\t%s\t%s\n' "$SESSION_ID" "$$" "$SESSION_START_TIME" "$SESSION_COMMAND" > "$owner_tmp" || return 1
  mv -f "$owner_tmp" "$OWNER_FILE"
}

cleanup() {
  local exit_code=$?

  trap - EXIT TERM INT
  for entry in "${PORT_FORWARD_ENTRIES[@]}"; do
    stop_port_forward_entry "$entry"
  done
  if state_directory_is_safe; then
    rm -f "$SESSION_PID_FILE"
  fi
  if session_owns_shared_resources; then
    remove_namespace_hosts_block
    cat $(dirname $0)/caddy.yaml | oc delete -f -
    oc delete configmap/caddyfile --ignore-not-found
    rm -f "$OWNER_FILE"
  fi
  release_launch_lock
  if [[ -z "$TMP_DIR" ]]; then
    echo "Refusing to remove an empty temporary-directory path." >&2
  else
    rm -rf "$TMP_DIR"
  fi

  return "$exit_code"
}

trap cleanup EXIT
trap 'exit 143' TERM
trap 'exit 130' INT

if ! prepare_state_directory; then
  exit 1
fi

SESSION_START_TIME=$(process_start_time "$$")
SESSION_COMMAND=$(process_command "$$")
if [[ -z "$SESSION_START_TIME" || -z "$SESSION_COMMAND" ]]; then
  echo "Unable to identify the proxy process safely; refusing to start." >&2
  exit 1
fi

if ! acquire_launch_lock; then
  exit 1
fi
if ! stop_previous_session; then
  exit 1
fi
: > "$SESSION_PID_FILE"
if ! write_session_owner; then
  echo "Unable to claim proxy session ownership safely." >&2
  exit 1
fi
release_launch_lock

SERVICES=$(oc get svc -o go-template='{{range .items}}{{.metadata.name}}{{";"}}{{range .spec.ports}}{{if .port}}{{.port}}{{";"}}{{end}}{{end}}{{" "}}{{end}}')
podname=$(oc get pod -o name | grep kafka-0 | awk -F "/" '{ print $2 }')
hostname=$(oc get service -o name | grep kafka-brokers | awk -F "/" '{ print $2 }')
build_hosts_block
if ! update_hosts_file "$HOSTS_BLOCK"; then
  exit 1
fi

for line in $SERVICES; do
  service=$(echo $line | awk -F ";" '{ print $1 }')
  ports=$(echo $line | cut -d ";" -f2- | tr ";" " ")
  for port in $ports; do
    echo "
    http://$service:$port {
      reverse_proxy {
        dynamic a $service $port
      }
    }
    http://$service.$NAMESPACE.svc:$port {
      reverse_proxy {
        dynamic a $service $port
      }
    }
    " >> "$TMP_DIR/Caddyfile"
  done
done

start_port_forward oc port-forward $(oc get pod -o name | grep kafka-0) 9092:9092
start_port_forward oc port-forward --address ::1 $(oc get pod -o name | grep featureflags | grep -v featureflags-db | grep -v featureflags-edge) 4242:4242
start_port_forward oc port-forward $(oc get service -o name | grep kafka-bridge-bridge-service) 8080:8080
start_port_forward oc port-forward $(oc get service -o name | grep wiremock-service) 8101:8000
start_port_forward oc port-forward $(oc get service -o name | grep prometheus-service) 9090:8000


oc delete configmap/caddyfile --ignore-not-found
oc create configmap caddyfile \
    --from-file="$TMP_DIR/Caddyfile"
cat $(dirname $0)/caddy.yaml | oc apply -f -
oc rollout restart deployment/caddy

oc wait --for=condition=Available deployment/swatch-database-db
start_port_forward oc port-forward --address ::1 deployment/swatch-database-db 5432:5432

oc rollout status deployment/caddy
start_port_forward oc port-forward deployment/caddy 9000:9000 8000:8000 5000:5000
wait "$LAST_PORT_FORWARD_PID"
