import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from "react";
import { clearCredentials, get, hasCredentials, setCredentials, setUnauthorizedHandler } from "./api";
import type { Me, Role } from "./types";

interface AuthState {
  me: Me | null;
  loading: boolean;
  login: (u: string, p: string) => Promise<void>;
  logout: () => void;
  refresh: () => Promise<void>;
  has: (...roles: Role[]) => boolean;
}

const Ctx = createContext<AuthState>(null as unknown as AuthState);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<Me | null>(null);
  const [loading, setLoading] = useState(hasCredentials());

  const refresh = useCallback(async () => {
    if (!hasCredentials()) { setMe(null); setLoading(false); return; }
    try {
      setMe(await get<Me>("/api/auth/me"));
    } catch {
      clearCredentials();
      setMe(null);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    setUnauthorizedHandler(() => { clearCredentials(); setMe(null); });
    refresh();
  }, [refresh]);

  const login = async (u: string, p: string) => {
    setCredentials(u.trim().toLowerCase(), p);
    try {
      setMe(await get<Me>("/api/auth/me"));
    } catch (e) {
      clearCredentials();
      throw e;
    }
  };
  const logout = () => { clearCredentials(); setMe(null); };
  const has = (...roles: Role[]) => !!me && roles.some((r) => me.roles.includes(r));
  return <Ctx.Provider value={{ me, loading, login, logout, refresh, has }}>{children}</Ctx.Provider>;
}

export const useAuth = () => useContext(Ctx);
