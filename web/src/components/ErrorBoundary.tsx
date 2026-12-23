import { Component, type ReactNode } from "react";
import { LoadFailed } from "@/components/LoadFailed";

/** Shows a failed page, for example a lazy page whose file a new release replaced. Another [page] clears the error. */
export class ErrorBoundary extends Component<{ page: string; children: ReactNode }, { error?: Error; page: string }> {
  state: { error?: Error; page: string } = { page: this.props.page };

  static getDerivedStateFromError(error: Error) {
    return { error };
  }

  static getDerivedStateFromProps(props: { page: string }, state: { page: string }) {
    return props.page === state.page ? null : { page: props.page, error: undefined };
  }

  render() {
    if (!this.state.error) return this.props.children;
    return <LoadFailed what="page" error={this.state.error} onRetry={() => window.location.reload()} />;
  }
}
