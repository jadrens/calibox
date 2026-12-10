/**
 * Serializes rapid node selections per group (matching mihomo-android's SelectionQueue.java).
 * Ensures at most one in-flight PUT /proxies/{group} per group while keeping optimistic UI.
 */
export class SelectionQueue {
  private committed: string;
  private inFlight: string | null = null;
  private queued: string | null = null;

  constructor(initial: string) {
    this.committed = initial;
  }

  running(): boolean {
    return this.inFlight !== null;
  }

  shown(): string {
    return this.queued ?? this.inFlight ?? this.committed;
  }

  choose(node: string): string | null {
    if (this.inFlight === null) {
      this.inFlight = node;
      return node;
    }
    this.queued = node;
    return null;
  }

  complete(sent: string, ok: boolean): string | null {
    if (ok) {
      this.committed = sent;
    }
    const next = this.queued;
    this.queued = null;
    if (next !== null) {
      this.inFlight = next;
      return next;
    }
    this.inFlight = null;
    return null;
  }
}
