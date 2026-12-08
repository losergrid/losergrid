import { Toaster as Sonner, type ToasterProps } from 'sonner'

/** Mount once at the app root; call `toast.success(...)` / `toast.error(...)` from `sonner`. */
export function Toaster(props: ToasterProps) {
    return <Sonner richColors closeButton position="bottom-right" {...props} />
}
export { toast } from 'sonner'
