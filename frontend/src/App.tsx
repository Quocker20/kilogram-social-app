import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom';
import { QueryClientProvider } from '@tanstack/react-query';
import { queryClient } from './lib/react-query';
import { ProtectedRoute } from './routes/ProtectedRoute';
import { PublicRoute } from './routes/PublicRoute';
import MainLayout from './layouts/MainLayout';
import Login from './pages/Login';
import Feed from './features/feed/Feed';
import Profile from './pages/Profile';
import Search from './pages/Search';
import EditProfile from './pages/EditProfile';
import Register from './pages/Register';
import Notifications from './pages/Notifications';
import DirectMessages from './pages/DirectMessages';
import PostDetailModal from './components/post/PostDetailModal';
import Explore from './pages/Explore';

const PlaceholderPage = ({ title }: { title: string }) => (
  <div className="py-20 text-center font-bold text-gray-400">
    {title} (Coming Soon)
  </div>
);

export default function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <BrowserRouter basename={import.meta.env.BASE_URL.replace(/\/$/, '') || '/'}>
        <Routes>
          {/* Auth Routes */}
          <Route element={<PublicRoute />}>
            <Route path="/login" element={<Login />} />
            <Route path="/register" element={<Register />} />
          </Route>

          {/* Protected App Shell */}
          <Route element={<ProtectedRoute />}>
            <Route element={<MainLayout />}>
              <Route path="/" element={<Feed />} />
              <Route path="/explore" element={<Explore />} />
              <Route path="/messages" element={<DirectMessages />} />
              <Route path="/search" element={<Search />} />
              <Route path="/accounts/edit" element={<EditProfile />} />
              <Route path="/notifications" element={<Notifications />} />
              <Route path="/create" element={<PlaceholderPage title="Create Post" />} />

              {/* MODIFIED: Dynamic routing to catch username from URL */}
              <Route path="/:username" element={<Profile />} />
            </Route>
          </Route>

          {/* Fallback to Home if route not found */}
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>

        {/* Global modals — rendered outside route tree to persist across navigation */}
        <PostDetailModal />
      </BrowserRouter>
    </QueryClientProvider>
  );
}