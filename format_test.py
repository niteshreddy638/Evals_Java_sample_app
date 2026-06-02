#!/usr/bin/env python3
"""Pretty-print context propagation test results. Pipe curl output to this script.

Usage:
  curl -s -X POST http://localhost:8080/test1/service-a ... | python3 format_test.py
"""
import json, sys

data = json.load(sys.stdin)
test_name = data.get("test", "Unknown test")

print()
print("═══════════════════════════════════════════════════")
print(f"  {test_name}")
print("═══════════════════════════════════════════════════")
print()

trace_ids = []

# Service A / Sender
for key, label in [
    ("service_a_llm", "Service A (HTTP Server)"),
    ("sender_llm", "Plain Java Sender"),
    ("plain_java_llm", "Plain Java Sender"),
]:
    if key in data:
        print(f"── {label} ──")
        print(f"  LLM Response: {data[key][:120]}...")
        baggage_key = key.replace("_llm", "_baggage")
        if baggage_key in data:
            baggage = json.loads(data[baggage_key])
            tp = baggage.get("traceparent", "")
            print(f"  traceparent:  {tp}")
            if tp:
                trace_ids.append(("Sender", tp.split("-")[1]))
            bg = baggage.get("baggage", "")
            if bg:
                print(f"  baggage:      {bg[:100]}...")
        print()

# Service B / Receiver
for key, label in [
    ("service_b_response", "Service B (HTTP Server)"),
    ("receiver_result", "Plain Java Receiver"),
    ("plain_java_result", "Plain Java Worker"),
]:
    if key in data:
        print(f"── {label} ──")
        if isinstance(data[key], str):
            try:
                sb = json.loads(data[key])
            except:
                print(f"  Raw: {data[key][:120]}...")
                continue
        else:
            sb = data[key]

        llm_key = next((k for k in ["llm_response", "worker_llm"] if k in sb), None)
        if llm_key:
            print(f"  LLM Response: {sb[llm_key][:120]}...")

        baggage_key = next((k for k in ["service_b_baggage", "service_b_context", "worker_baggage"] if k in sb), None)
        if baggage_key:
            sb_baggage = json.loads(sb[baggage_key])
            tp = sb_baggage.get("traceparent", "")
            print(f"  traceparent:  {tp}")
            if tp:
                trace_ids.append(("Receiver", tp.split("-")[1]))
        print()

# Service B status
if "service_b_status" in data:
    print(f"  HTTP Status:  {data['service_b_status']}")
    print()

# Trace linking
if len(trace_ids) >= 2:
    print("── Trace Linking ──")
    for label, tid in trace_ids:
        print(f"  {label} trace ID: {tid}")
    all_same = len(set(tid for _, tid in trace_ids)) == 1
    print(f"  Linked: {'✅ YES (same trace ID)' if all_same else '❌ NO (different trace IDs)'}")
    print()

print(f"  Success: {data.get('success', 'unknown')}")
print()
