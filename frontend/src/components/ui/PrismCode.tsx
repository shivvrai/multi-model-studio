import { Highlight, type PrismTheme } from "prism-react-renderer";
import { useTheme } from "../../lib/theme";

const INK_LIGHT: PrismTheme = {
  plain: { color: "#1C1917", backgroundColor: "#F6F5F0" },
  styles: [
    { types: ["comment", "prolog", "doctype", "cdata"], style: { color: "#78716C", fontStyle: "italic" } },
    { types: ["punctuation"], style: { color: "#78716C" } },
    { types: ["property", "tag", "constant", "symbol", "deleted"], style: { color: "#1F6F5C" } },
    { types: ["boolean", "number"], style: { color: "#9A3412" } },
    { types: ["string", "char", "attr-value", "inserted"], style: { color: "#2F7D4F" } },
    { types: ["operator", "entity", "url"], style: { color: "#57534E" } },
    { types: ["keyword", "atrule", "attr-name", "selector"], style: { color: "#2C5282" } },
    { types: ["function", "class-name"], style: { color: "#1C1917", fontWeight: "600" } },
  ],
};

const INK_DARK: PrismTheme = {
  plain: { color: "#EDEBE7", backgroundColor: "#141312" },
  styles: [
    { types: ["comment", "prolog", "doctype", "cdata"], style: { color: "#A8A29E", fontStyle: "italic" } },
    { types: ["punctuation"], style: { color: "#A8A29E" } },
    { types: ["property", "tag", "constant", "symbol", "deleted"], style: { color: "#3A9C83" } },
    { types: ["boolean", "number"], style: { color: "#FDBA74" } },
    { types: ["string", "char", "attr-value", "inserted"], style: { color: "#4AA670" } },
    { types: ["operator", "entity", "url"], style: { color: "#D6D3CD" } },
    { types: ["keyword", "atrule", "attr-name", "selector"], style: { color: "#93C5FD" } },
    { types: ["function", "class-name"], style: { color: "#EDEBE7", fontWeight: "600" } },
  ],
};

export default function PrismCode({ code, language = "json" }: { code: string; language?: string }) {
  const { theme } = useTheme();
  const prismTheme = theme === "dark" ? INK_DARK : INK_LIGHT;

  return (
    <Highlight theme={prismTheme} code={code} language={language}>
      {({ className, style, tokens, getLineProps, getTokenProps }) => (
        <pre
          className={className}
          style={{
            ...style,
            margin: 0,
            padding: "10px 12px",
            fontSize: "12px",
            lineHeight: 1.55,
            overflowX: "auto",
            fontFamily: "var(--font-mono)",
            whiteSpace: "pre-wrap",
            wordBreak: "break-word",
          }}
        >
          {tokens.map((line, i) => (
            <div key={i} {...getLineProps({ line })}>
              {line.map((token, key) => (
                <span key={key} {...getTokenProps({ token })} />
              ))}
            </div>
          ))}
        </pre>
      )}
    </Highlight>
  );
}
