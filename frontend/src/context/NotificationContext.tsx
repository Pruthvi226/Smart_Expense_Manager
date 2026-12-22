import { createContext, useContext } from 'react';
import type { NotificationItem } from '../types';

interface NotificationContextType {
  notifications: NotificationItem[];
  unreadCount: number;
  addNotification: (title: string, message: string, type?: NotificationItem['type']) => void;
  markAllAsRead: () => void;
  clearAll: () => void;
  toast: NotificationItem | null;
  loadError: string;
  refreshNotifications: () => Promise<void>;
}

export const NotificationContext = createContext<NotificationContextType>({
  notifications: [],
  unreadCount: 0,
  addNotification: () => {},
  markAllAsRead: () => {},
  clearAll: () => {},
  toast: null,
  loadError: '',
  refreshNotifications: async () => {},
});

export const useNotifications = () => useContext(NotificationContext);
