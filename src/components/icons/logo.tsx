// MultiFace by Naimat: an "M" with two fading echoes behind it, one face
// becoming many. Drawn in currentColor so it follows the theme.
export const Logo = (props: React.SVGProps<SVGSVGElement>) => (
  <svg
    xmlns="http://www.w3.org/2000/svg"
    width={1200}
    height={1200}
    role="graphics-symbol img"
    fill="currentColor"
    viewBox="0 0 900 900"
    {...props}
  >
    <title>MultiFace by Naimat</title>
    <path
      opacity={0.22}
      d="M130 720V180h120l140 230 140-230h120v540H530V400L410 590h-40L250 400v320z"
    />
    <path
      opacity={0.45}
      d="M175 720V180h120l140 230 140-230h120v540H575V400L455 590h-40L295 400v320z"
    />
    <path d="M220 720V180h120l140 230 140-230h120v540H620V400L500 590h-40L340 400v320z" />
  </svg>
);
