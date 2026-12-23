import { QueryClient } from '@tanstack/react-query';
import { useAuthStore } from '../store/authStore';
import { useChatStore } from '../store/chatStore';
import { useNotificationStore } from '../store/notificationStore';

export const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 1000 * 60 * 5, // Data remains fresh for 5 minutes
      retry: 1,                 // Retry failed requests once
      refetchOnWindowFocus: false,
    },
  },
});

// Cached data belongs to the signed-in user (feed, suggestions, notifications
// are not keyed by user), so drop it all whenever the account changes.
useAuthStore.subscribe((state, previous) => {
  if (state.user?.id !== previous.user?.id) {
    queryClient.clear();
    useChatStore.setState(useChatStore.getInitialState(), true);
    useNotificationStore.setState(useNotificationStore.getInitialState(), true);
  }
});
