import { createContext, useCallback, useContext, useState, type ReactNode } from "react";
import * as ToastPrimitive from "@radix-ui/react-toast";
import { AlertCircle, CheckCircle2, Info, X } from "lucide-react";
import { cn } from "../../lib/utils";

type ToastTone = "info" | "success" | "error";

interface ToastItem {
  id: number;
  title: string;
  description?: string;
  tone: ToastTone;
}

interface ToastCtx {
  notify: (item: Omit<ToastItem, "id">) => void;
  success: (title: string, description?: string) => void;
  error: (title: string, description?: string) => void;
  info: (title: string, description?: string) => void;
}

const Ctx = createContext<ToastCtx>({
  notify: () => {},
  success: () => {},
  error: () => {},
  info: () => {},
});

let nextId = 1;

export function ToastProvider({ children }: { children: ReactNode }) {
  const [items, setItems] = useState<ToastItem[]>([]);

  const notify = useCallback((item: Omit<ToastItem, "id">) => {
    const id = nextId++;
    setItems((xs) => [...xs.slice(-3), { ...item, id }]);
  }, []);

  const success = useCallback((title: string, description?: string) => notify({ title, description, tone: "success" }), [notify]);
  const error = useCallback((title: string, description?: string) => notify({ title, description, tone: "error" }), [notify]);
  const info = useCallback((title: string, description?: string) => notify({ title, description, tone: "info" }), [notify]);

  const remove = (id: number) => setItems((xs) => xs.filter((x) => x.id !== id));

  return (
    <Ctx.Provider value={{ notify, success, error, info }}>
      <ToastPrimitive.Provider swipeDirection="right" duration={3600}>
        {children}
        {items.map((t) => {
          const Icon = t.tone === "success" ? CheckCircle2 : t.tone === "error" ? AlertCircle : Info;
          return (
            <ToastPrimitive.Root
              key={t.id}
              open
              onOpenChange={(open) => { if (!open) remove(t.id); }}
              className={cn(
                "flex items-start gap-2.5 rounded-[8px] border bg-[var(--panel)] p-3 text-[13px] text-[var(--text)]",
                t.tone === "error" ? "border-[var(--error-border)]" : t.tone === "success" ? "border-[var(--success-border)]" : "border-[var(--border)]",
              )}
            >
              <Icon
                className={cn(
                  "mt-0.5 h-4 w-4 shrink-0",
                  t.tone === "success" ? "text-[var(--success)]" : t.tone === "error" ? "text-[var(--error)]" : "text-[var(--accent)]",
                )}
              />
              <div className="min-w-0 flex-1">
                <ToastPrimitive.Title className="font-medium leading-4">{t.title}</ToastPrimitive.Title>
                {t.description && (
                  <ToastPrimitive.Description className="mt-1 text-[12px] text-[var(--text-muted)]">
                    {t.description}
                  </ToastPrimitive.Description>
                )}
              </div>
              <ToastPrimitive.Close
                className="inline-flex h-5 w-5 items-center justify-center rounded text-[var(--text-muted)] hover:text-[var(--text)] cursor-pointer"
                aria-label="Dismiss"
              >
                <X className="h-3.5 w-3.5" />
              </ToastPrimitive.Close>
            </ToastPrimitive.Root>
          );
        })}
        <ToastPrimitive.Viewport className="fixed bottom-4 right-4 z-[60] flex w-80 max-w-[calc(100vw-2rem)] flex-col gap-2 outline-none" />
      </ToastPrimitive.Provider>
    </Ctx.Provider>
  );
}

export const useToast = () => useContext(Ctx);
