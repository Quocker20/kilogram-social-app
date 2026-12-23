import axios from 'axios';
import { useAuthStore } from '../store/authStore';

export const apiClient = axios.create({
  // Fallback to localhost if env variable is missing
  baseURL: import.meta.env.VITE_API_URL || 'http://localhost:8080/api',
  headers: {
    'Content-Type': 'application/json',
  },
});

// Request Interceptor: Attach JWT token
apiClient.interceptors.request.use(
  (config) => {
    const token = useAuthStore.getState().token;
    if (token && config.headers) {
      config.headers.Authorization = `Bearer ${token}`;
    }
    return config;
  },
  (error) => Promise.reject(error)
);

// Response Interceptor: Handle global errors (e.g., Token expired)
apiClient.interceptors.response.use(
  (response) => response,
  (error) => {
    if (error.response?.status === 401) {
      const base = import.meta.env.BASE_URL.replace(/\/$/, '');
      const authPages = ['/login', '/register'];
      const isOnAuthPage = authPages.some((p) =>
        window.location.pathname.startsWith(base + p)
      );

      if (!isOnAuthPage) {
        useAuthStore.getState().logout();
        window.location.replace(`${base}/login`);
      }
    }
    return Promise.reject(error);
  }
);