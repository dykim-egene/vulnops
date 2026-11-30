import { Route, Routes } from 'react-router';
import { HealthBadge } from './HealthBadge';

function Home() {
  return (
    <main>
      <h1>VulnOps</h1>
      <HealthBadge />
    </main>
  );
}

export function App() {
  return (
    <Routes>
      <Route path="/" element={<Home />} />
      <Route path="*" element={<Home />} />
    </Routes>
  );
}
